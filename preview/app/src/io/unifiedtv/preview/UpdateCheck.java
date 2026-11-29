package io.unifiedtv.preview;

import android.app.Activity;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Check for updates (launcher app only, off by default; docs/SIGNING.md), the Android side of {@link Updates}.
 *
 * <p>Looking: only while the household's switch is on, at most once a day ({@link Updates#due}), off the main thread on
 * {@link Lanes#net()}. When a screen of the launcher comes to the front and a look is due, one request goes to GitHub's
 * list of this repository's releases ({@code BuildConfig.UPDATE_REPOSITORY}). A newer launcher is remembered for Settings
 * &gt; Updates &amp; About and announced by one calm notification (no sound, no pop-up, nothing opens by itself). With the
 * switch off nothing is ever sent.
 *
 * <p>Installing: only when an adult presses the row (or the notification, which opens that row). The APK is downloaded
 * into the app's own storage within {@link Updates#MAX_APK_BYTES}, then read back with PackageManager: it must be the
 * launcher, newer, and signed with exactly the installed app's certificate ({@link Updates#refusal}); otherwise it is
 * deleted and the reason shown. Then it goes to Android's own installer (a PackageInstaller session that requires the
 * household's confirmation), whose prompt the household answers; the first time Android may also ask to allow installs
 * from Unified TV. Nothing is ever installed silently, and never over the clean-up's debugging link.
 */
final class UpdateCheck {
    private UpdateCheck() {}

    /** The network, replaced in tests so that no test touches it (and so they can count the requests). */
    interface Http {
        /** The text of one GET, within {@code limit} bytes. */
        String text(String url, long limit) throws IOException;
        /** One download into {@code to}, within {@code limit} bytes. */
        void download(String url, File to, long limit) throws IOException;
    }
    static volatile Http http = new Net();
    /** Where looks and downloads run (tests: on the calling thread). */
    static volatile Executor lane = Lanes.net();
    static volatile LongSupplier clock = System::currentTimeMillis;
    static final String CHANNEL = "updates";
    static final int NOTICE = 7301;
    /** How long after one try a resumed screen may ask again (the day rule is in {@link Updates#due}). */
    private static final long RETRY_MS = 10L * 60 * 1000;
    private static volatile long nextTry;
    /** A download and check in progress (the row says so instead of offering a second one). */
    static volatile boolean installing;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(HouseholdSettings.PREFS, 0); }
    static boolean on(Context c) { return prefs(c).getBoolean(Updates.ON, false); }

    /** From PreviewApp: in the launcher only, each screen coming to the front may start a due look. */
    static void watch(Application app) {
        if (Updates.offered(app.getPackageName())) app.registerActivityLifecycleCallbacks(SCREENS);
    }
    static final Application.ActivityLifecycleCallbacks SCREENS = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityResumed(Activity a) { maybe(a.getApplicationContext()); }
        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        @Override public void onActivityDestroyed(Activity a) {}
    };

    /** A look on the network lane if this is the launcher, the switch is on and a day has passed; otherwise nothing. */
    static void maybe(Context c) {
        if (!Updates.offered(c.getPackageName())) return;
        long now = clock.getAsLong();
        if (now < nextTry) return;
        nextTry = now + RETRY_MS;
        soon(c, null);
    }
    /** As {@link #maybe}, at once (the switch was just turned on); {@code done} runs on the lane afterwards. */
    static void soon(Context c, Runnable done) {
        if (!Updates.offered(c.getPackageName()) || !on(c) || !Updates.due(prefs(c).getLong(Updates.LAST, 0), clock.getAsLong())) return;
        Context app = c.getApplicationContext();
        lane.execute(() -> { check(app); if (done != null) done.run(); });
    }

    /** One look, on a worker thread: only with the switch on and a look due. Returns what it found (null: nothing newer). */
    static Updates.Offer check(Context c) {
        SharedPreferences p = prefs(c);
        long now = clock.getAsLong();
        if (!p.getBoolean(Updates.ON, false) || !Updates.due(p.getLong(Updates.LAST, 0), now)) return null;
        String url = Updates.releasesUrl(BuildConfig.UPDATE_REPOSITORY);
        if (url == null) return null;
        // Counted before asking, so a failing network is still asked only once a day.
        p.edit().putLong(Updates.LAST, now).apply();
        String json;
        try {
            json = http.text(url, Updates.MAX_LIST_BYTES);
        } catch (IOException e) {
            p.edit().putString(Updates.RESULT, "GitHub couldn't be reached. Unified TV will look again tomorrow.").apply();
            return null;
        }
        Updates.Offer offer = Updates.pick(json, installedCode(c), BuildConfig.UPDATE_REPOSITORY);
        if (offer == null) {
            forgetOffer(c);
            p.edit().putString(Updates.RESULT, "Unified TV is up to date.").apply();
            return null;
        }
        p.edit().putString(Updates.FOUND_VERSION, offer.version).putLong(Updates.FOUND_CODE, offer.code).putString(Updates.FOUND_URL, offer.url)
                .putLong(Updates.FOUND_SIZE, offer.size).remove(Updates.RESULT).apply();
        notice(c, offer);
        return offer;
    }

    /** The newer launcher found last time, or null (none, or it is installed now). */
    static Updates.Offer saved(Context c) {
        SharedPreferences p = prefs(c);
        long code = p.getLong(Updates.FOUND_CODE, 0);
        String url = p.getString(Updates.FOUND_URL, null), version = p.getString(Updates.FOUND_VERSION, "");
        if (url == null || code <= installedCode(c)) return null;
        return new Updates.Offer(version, code, url, p.getLong(Updates.FOUND_SIZE, 0), "");
    }

    /** The switch went off: what was found is forgotten and its notification removed (the last look's time is kept). */
    static void forgetOffer(Context c) {
        prefs(c).edit().remove(Updates.FOUND_VERSION).remove(Updates.FOUND_CODE).remove(Updates.FOUND_URL).remove(Updates.FOUND_SIZE).apply();
        NotificationManager m = c.getSystemService(NotificationManager.class);
        if (m != null) try { m.cancel(NOTICE); } catch (RuntimeException ignored) {}
    }

    static long installedCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); } catch (Exception e) { return Long.MAX_VALUE; }
    }

    /** One calm notification: no sound or pop-up; pressing it opens Settings at this row, which asks the adult PIN. */
    private static void notice(Context c, Updates.Offer offer) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        if (m == null || !m.areNotificationsEnabled()) return;
        try {
            m.createNotificationChannel(new NotificationChannel(CHANNEL, "Unified TV updates", NotificationManager.IMPORTANCE_LOW));
            Intent open = new Intent(c, SettingsActivity.class).putExtra("category", SettingsActivity.ABOUT).putExtra(UpdatePage.INSTALL, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent tap = PendingIntent.getActivity(c, NOTICE, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            m.notify(NOTICE, new Notification.Builder(c, CHANNEL).setContentTitle(offer.words()).setContentText("Settings > Updates & About. Nothing installs until you confirm.")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done).setCategory(Notification.CATEGORY_STATUS).setContentIntent(tap).setAutoCancel(true).build());
        } catch (RuntimeException ignored) {}
    }

    // --- installing

    /**
     * Downloads the saved offer, checks it and hands it to Android's installer, on the network lane. {@code words} hears
     * plain words for the household (on the lane: post them to the screen).
     */
    static void install(Context c, Consumer<String> words) {
        Updates.Offer offer = saved(c);
        if (offer == null) { words.accept("There is no newer Unified TV to install."); return; }
        if (installing) { words.accept("The update is already downloading."); return; }
        installing = true;
        Context app = c.getApplicationContext();
        lane.execute(() -> {
            File file = new File(new File(app.getFilesDir(), "updates"), "next.apk");
            try {
                words.accept(prepare(app, offer, file));
            } finally {
                installing = false;
            }
        });
    }

    /** Download, check and hand over; returns what to tell the household. The file is deleted unless Android has it. */
    static String prepare(Context c, Updates.Offer offer, File file) {
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return "There is no room to download the update.";
        if (file.exists() && !file.delete()) return "An earlier download couldn't be removed.";
        try {
            http.download(offer.url, file, Updates.MAX_APK_BYTES);
            String no = inspect(c, file);
            if (no != null) return no;
            commit(c, file);
            return "Android will now ask you to confirm the update. The first time, it may ask you to allow installs from Unified TV: choose Allow, then confirm. Your settings stay.";
        } catch (IOException e) {
            String m = e.getMessage();
            return m != null && m.startsWith("The download") ? m + " Nothing was installed." : "The update couldn't be downloaded. Nothing was installed; try again later.";
        } catch (RuntimeException e) {
            return "Android's installer couldn't take the update. Nothing was installed.";
        } finally {
            if (!file.delete()) file.deleteOnExit();
        }
    }

    /** Why the downloaded APK must not be installed, or null: from the file itself, never from its name. */
    static String inspect(Context c, File file) {
        PackageManager pm = c.getPackageManager();
        PackageInfo apk = pm.getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        List<byte[]> apkSigners = signers(apk);
        if (apk != null && apkSigners.isEmpty()) {
            // Some Android versions read an archive's certificates only the older way.
            @SuppressWarnings("deprecation") PackageInfo old = pm.getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNATURES);
            apkSigners = signers(old);
        }
        List<byte[]> mine;
        long installed;
        try {
            PackageInfo me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            mine = signers(me);
            installed = me.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            mine = new ArrayList<>();
            installed = Long.MAX_VALUE;
        }
        return Updates.refusal(apk == null ? null : apk.packageName, apk == null ? 0 : apk.getLongVersionCode(), apkSigners, installed, mine, file.length());
    }

    /** The certificates that signed this package now (not past ones), as bytes; empty when none could be read. */
    @SuppressWarnings("deprecation")
    static List<byte[]> signers(PackageInfo info) {
        List<byte[]> out = new ArrayList<>();
        if (info == null) return out;
        Signature[] s = null;
        if (info.signingInfo != null) s = info.signingInfo.getApkContentsSigners();
        if ((s == null || s.length == 0) && info.signatures != null) s = info.signatures;
        if (s != null) for (Signature one : s) if (one != null) out.add(one.toByteArray());
        return out;
    }

    /** Hands the checked APK to Android's installer; Android's own prompt follows (UpdateInstallReceiver). */
    private static void commit(Context c, File file) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(Updates.LAUNCHER);
        params.setSize(file.length());
        // Never silent: Android always asks the household, even for an app updating itself.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(file); OutputStream out = session.openWrite("base.apk", 0, file.length())) {
                Updates.copy(in, out, Updates.MAX_APK_BYTES);
                session.fsync(out);
            }
            Intent status = new Intent(c, UpdateInstallReceiver.class).setPackage(c.getPackageName());
            PendingIntent sender = PendingIntent.getBroadcast(c, id, status, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(sender.getIntentSender());
        } catch (IOException | RuntimeException e) {
            try { installer.abandonSession(id); } catch (RuntimeException ignored) {}
            throw e;
        }
    }

    // --- the network: plain HttpURLConnection, fixed hosts, timeouts and bounded sizes

    static final class Net implements Http {
        @Override public String text(String url, long limit) throws IOException {
            HttpURLConnection c = open(url);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            try {
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("GitHub answered " + code);
                try (InputStream in = c.getInputStream()) { return Streams.text(in, limit, "The list of releases was too large."); }
            } finally { c.disconnect(); }
        }
        @Override public void download(String url, File to, long limit) throws IOException {
            String at = url;
            // GitHub answers a release download with a redirect to its file store; each hop must stay on GitHub, over HTTPS.
            for (int hop = 0; hop < 5; hop++) {
                HttpURLConnection c = open(at);
                try {
                    int code = c.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String next = c.getHeaderField("Location");
                        if (next == null) throw new IOException("redirect without a place");
                        at = new URL(new URL(at), next).toString();
                        continue;
                    }
                    if (code != 200) throw new IOException("GitHub answered " + code);
                    long length = c.getContentLengthLong();
                    if (length > limit) throw new IOException("The download was larger than an update can be.");
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(to)) {
                        Updates.copy(in, out, limit);
                        out.getFD().sync();
                    }
                    return;
                } finally { c.disconnect(); }
            }
            throw new IOException("too many redirects");
        }
        private static HttpURLConnection open(String url) throws IOException {
            URL u = new URL(url);
            if (!allowed(u)) throw new IOException("not GitHub over HTTPS");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(10000); c.setReadTimeout(20000); c.setInstanceFollowRedirects(false); c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "UnifiedTV-update-check");
            return c;
        }
    }

    /** HTTPS to GitHub, its API or its file store only. */
    static boolean allowed(URL u) {
        if (!"https".equals(u.getProtocol()) || u.getUserInfo() != null || (u.getPort() != -1 && u.getPort() != 443)) return false;
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
        return host.equals("github.com") || host.equals("api.github.com") || host.endsWith(".githubusercontent.com");
    }
}
