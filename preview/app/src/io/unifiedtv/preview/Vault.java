package io.unifiedtv.preview;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.security.InvalidKeyException;
import java.security.KeyStore;
import java.util.concurrent.Callable;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts the entire connection record. No tokens, hosts or user IDs in plain preferences. */
final class Vault {
    private static final String ALIAS = "unified-tv-connections-v1";
    private final Context context;
    Vault(Context context) { this.context = context; }
    /**
     * Tests only (SET-005 round-trip test): a key in place of the Android Keystore's, which JVM tests don't have. Production
     * never sets it, so on a TV the key always comes from the Keystore below: non-exportable, AES-256-GCM, a fresh IV per
     * save and the record's id bound in as associated data. There is no plaintext fallback: without a key, save and read throw.
     */
    static volatile SecretKey testKey;
    /** Tests only: stands in for the Android Keystore lookup itself, so the handle cache below can be checked. */
    static volatile Callable<SecretKey> keystoreForTests;

    /**
     * The Keystore's handle for the key, looked up once per process (2 GB TVs, owner's Sony: every record read used to
     * open the Keystore, load it, look for the alias and fetch the key before decrypting). Only the handle is kept: the
     * key itself never leaves the Keystore, and no decrypted record is kept anywhere. {@code from} says which source the
     * handle came from, so a test that swaps the source never gets the old one. Dropped (and looked up again once) when the
     * Keystore turns the handle down.
     */
    private static final class Handle {
        final Object from; final SecretKey key;
        Handle(Object from, SecretKey key) { this.from = from; this.key = key; }
    }
    private static volatile Handle handle;
    private static final Object LOOKUP = new Object();

    private static SecretKey key() throws Exception {
        SecretKey t = testKey;
        if (t != null) { if (handle != null) handle = null; return t; }   // the test hook changed: the kept handle goes
        Callable<SecretKey> stand = keystoreForTests;
        Object from = stand != null ? stand : ALIAS;
        Handle h = handle;
        if (h != null && h.from == from) return h.key;
        synchronized (LOOKUP) {   // one lookup (and at most one key made) however many threads ask at once
            h = handle;
            if (h != null && h.from == from) return h.key;
            SecretKey k = stand != null ? stand.call() : keystore();
            if (k == null) throw new java.security.KeyStoreException("no key");
            handle = new Handle(from, k);
            return k;
        }
    }
    private static SecretKey keystore() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            gen.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }
    /** A kept handle the Keystore turned down (invalidated, or the Keystore restarted): forget it and look it up again, once. */
    private static Cipher cipher(int mode, GCMParameterSpec spec) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKey k = key();
        try { init(cipher, mode, k, spec); }
        catch (InvalidKeyException | java.security.ProviderException e) {
            if (testKey != null) throw e;
            synchronized (LOOKUP) { Handle h = handle; if (h != null && h.key == k) handle = null; }
            cipher = Cipher.getInstance("AES/GCM/NoPadding");   // a fresh one: a failed init can leave no provider to choose
            init(cipher, mode, key(), spec);
        }
        return cipher;
    }
    private static void init(Cipher cipher, int mode, SecretKey k, GCMParameterSpec spec) throws Exception {
        if (spec == null) cipher.init(mode, k); else cipher.init(mode, k, spec);
    }
    /**
     * Tests only: reads made on the main thread while {@link OffMain#strict} is on. Counted rather than thrown, because
     * callers turn any failure into "not set up", which would hide the read. Never counted on a TV (strict is off there).
     */
    static final java.util.concurrent.atomic.AtomicInteger mainThreadReads = new java.util.concurrent.atomic.AtomicInteger();
    /** Keystore and storage: never on the main thread (OffMain; Settings and setup draw from remembered answers instead). */
    JSONObject read(String id) throws Exception {
        if (OffMain.strict && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) mainThreadReads.incrementAndGet();
        String raw = context.getSharedPreferences("vault", 0).getString(id, "");
        if (raw.isEmpty()) return new JSONObject();
        String[] bits = raw.split(":", 2);
        Cipher cipher = cipher(Cipher.DECRYPT_MODE, new GCMParameterSpec(128, Base64.decode(bits[0], Base64.NO_WRAP)));
        cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new JSONObject(new String(cipher.doFinal(Base64.decode(bits[1], Base64.NO_WRAP)), java.nio.charset.StandardCharsets.UTF_8));
    }
    void save(String id, JSONObject value) throws Exception {
        Cipher cipher = cipher(Cipher.ENCRYPT_MODE, null);
        cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] data = cipher.doFinal(value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String raw = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP);
        if (!context.getSharedPreferences("vault", 0).edit().putString(id, raw).commit()) throw new java.io.IOException();
    }
    void forget(String id) { context.getSharedPreferences("vault", 0).edit().remove(id).apply(); }
    static String mediaKey(Context c) { return "media-" + c.getSharedPreferences("unified-tv-preview",0).getString("profile","adult"); }
}
