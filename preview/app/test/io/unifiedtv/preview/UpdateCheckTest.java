package io.unifiedtv.preview;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageInstaller;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Check for updates, the Android side (docs/SIGNING.md): with the switch off nothing is ever sent; on, at most one look a
 * day; a newer release is remembered for Settings; a download that isn't a newer launcher with the same key is refused and
 * deleted before Android's installer sees it. The network is a fake that counts requests.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 30)
public class UpdateCheckTest {
    static final long T = 1_800_000_000_000L, HOUR = 60L * 60 * 1000;
    Application app;
    final List<String> asked = new ArrayList<>();
    String answer = "[]";
    long now = T;
    byte[] served = new byte[0];
    IOException downloadFails;

    @Before public void fakes() {
        app = RuntimeEnvironment.getApplication();
        UpdateCheck.prefs(app).edit().clear().apply();
        UpdateCheck.lane = Runnable::run;
        UpdateCheck.clock = () -> now;
        UpdateCheck.http = new UpdateCheck.Http() {
            @Override public String text(String url, long limit) { asked.add(url); return answer; }
            @Override public void download(String url, File to, long limit) throws IOException {
                asked.add(url);
                if (downloadFails != null) throw downloadFails;
                try (FileOutputStream out = new FileOutputStream(to)) { out.write(served); }
            }
        };
    }
    @After public void real() {
        UpdateCheck.lane = Lanes.net(); UpdateCheck.clock = System::currentTimeMillis; UpdateCheck.http = new UpdateCheck.Net(); UpdateCheck.installing = false;
    }

    /** This test app, seen as another package (the launcher, the preview or a review build). */
    Context as(String pkg) {
        return new ContextWrapper(app) { @Override public String getPackageName() { return pkg; } @Override public Context getApplicationContext() { return app; } };
    }
    void switchOn(boolean on) { UpdateCheck.prefs(app).edit().putBoolean(Updates.ON, on).apply(); }
    String newer(long code) throws Exception {
        String repo = BuildConfig.UPDATE_REPOSITORY, name = "UnifiedTV-Launcher-0.6-" + code + ".apk";
        JSONObject asset = new JSONObject().put("name", name).put("size", 30_000_000).put("state", "uploaded")
                .put("browser_download_url", "https://github.com/" + repo + "/releases/download/v0.6/" + name);
        return new JSONArray().put(new JSONObject().put("tag_name", "v0.6").put("draft", false).put("assets", new JSONArray().put(asset))).toString();
    }

    @Test public void switchedOffNothingIsEverSent() {
        assertFalse("off by default", UpdateCheck.on(app));
        assertNull(UpdateCheck.check(app));
        UpdateCheck.soon(as(Updates.LAUNCHER), null);
        UpdateCheck.maybe(as(Updates.LAUNCHER));
        UpdateCheck.SCREENS.onActivityResumed(org.robolectric.Robolectric.buildActivity(android.app.Activity.class).get());
        assertTrue("no request with the switch off: " + asked, asked.isEmpty());
        assertEquals("not even the time of a look is written", 0, UpdateCheck.prefs(app).getLong(Updates.LAST, 0));
    }

    @Test public void onlyTheLauncherEverLooks() {
        switchOn(true);
        UpdateCheck.soon(as("io.unifiedtv.preview"), null);
        UpdateCheck.soon(as("io.unifiedtv.launcher.devicecheck"), null);
        assertTrue("the preview and the review build never look", asked.isEmpty());
        UpdateCheck.soon(as(Updates.LAUNCHER), null);
        assertEquals(1, asked.size());
        assertEquals(Updates.releasesUrl(BuildConfig.UPDATE_REPOSITORY), asked.get(0));
    }

    @Test public void atMostOneLookADay() {
        switchOn(true);
        UpdateCheck.check(app);
        assertEquals(1, asked.size());
        now = T + HOUR; UpdateCheck.check(app); UpdateCheck.soon(as(Updates.LAUNCHER), null);
        now = T + 23 * HOUR; UpdateCheck.check(app);
        assertEquals("still one look within the day", 1, asked.size());
        now = T + 24 * HOUR; UpdateCheck.check(app);
        assertEquals(2, asked.size());
        assertEquals(T + 24 * HOUR, UpdateCheck.prefs(app).getLong(Updates.LAST, 0));
    }

    @Test public void aFailedLookStillCountsForTheDay() {
        switchOn(true);
        UpdateCheck.http = new UpdateCheck.Http() {
            @Override public String text(String url, long limit) throws IOException { asked.add(url); throw new IOException("offline"); }
            @Override public void download(String url, File to, long limit) {}
        };
        assertNull(UpdateCheck.check(app));
        now = T + HOUR; UpdateCheck.check(app);
        assertEquals(1, asked.size());
        assertTrue(UpdateCheck.prefs(app).getString(Updates.RESULT, "").contains("couldn't be reached"));
    }

    @Test public void aNewerReleaseIsRememberedForSettingsAndForgottenWhenSwitchedOff() throws Exception {
        switchOn(true);
        long installed = UpdateCheck.installedCode(app);
        answer = newer(installed + 1);
        Updates.Offer o = UpdateCheck.check(app);
        assertNotNull(o);
        assertEquals(installed + 1, o.code);
        assertEquals(installed + 1, UpdateCheck.saved(app).code);
        assertTrue(UpdateCheck.saved(app).words().startsWith("Unified TV 0.6 ("));
        UpdateCheck.forgetOffer(app);
        assertNull(UpdateCheck.saved(app));
        now = T + 25 * HOUR; answer = newer(installed);
        assertNull("the same version is not offered", UpdateCheck.check(app));
        assertEquals("Unified TV is up to date.", UpdateCheck.prefs(app).getString(Updates.RESULT, ""));
    }

    Updates.Offer offer() { return new Updates.Offer("0.6", UpdateCheck.installedCode(app) + 1, "https://github.com/" + BuildConfig.UPDATE_REPOSITORY + "/releases/download/v/x.apk", 10, "v"); }

    @Test public void aDownloadThatIsntAnAppIsRefusedAndDeleted() {
        File file = new File(new File(app.getFilesDir(), "updates"), "next.apk");
        served = "not an APK at all".getBytes();
        String words = UpdateCheck.prepare(app, offer(), file);
        assertTrue(words, words.contains("isn't an Android app") && words.contains("nothing was installed"));
        assertFalse("the refused download is deleted", file.exists());
        served = new byte[0];
        assertTrue(UpdateCheck.prepare(app, offer(), file).contains("empty"));
        assertFalse(file.exists());
    }

    @Test public void anOversizeDownloadStopsWithPlainWords() {
        File file = new File(new File(app.getFilesDir(), "updates"), "next.apk");
        downloadFails = new IOException("The download was larger than an update can be.");
        String words = UpdateCheck.prepare(app, offer(), file);
        assertEquals("The download was larger than an update can be. Nothing was installed.", words);
        downloadFails = new IOException("GitHub answered 404");
        assertTrue(UpdateCheck.prepare(app, offer(), file).contains("couldn't be downloaded"));
        assertFalse(file.exists());
    }

    @Test public void installingNeedsAFoundUpdate() {
        List<String> said = new ArrayList<>();
        UpdateCheck.install(app, said::add);
        assertEquals("There is no newer Unified TV to install.", said.get(0));
        assertTrue("nothing downloaded", asked.isEmpty());
    }

    @Test public void downloadsStayOnGitHubOverHttps() throws Exception {
        assertTrue(UpdateCheck.allowed(new URL("https://github.com/o/r/releases/download/v/x.apk")));
        assertTrue(UpdateCheck.allowed(new URL("https://objects.githubusercontent.com/github-production-release-asset/1")));
        assertTrue(UpdateCheck.allowed(new URL("https://api.github.com/repos/o/r/releases")));
        assertFalse(UpdateCheck.allowed(new URL("http://github.com/o/r/releases/download/v/x.apk")));
        assertFalse(UpdateCheck.allowed(new URL("https://github.com.example.org/x.apk")));
        assertFalse(UpdateCheck.allowed(new URL("https://evilgithubusercontent.com/x.apk")));
        assertFalse(UpdateCheck.allowed(new URL("https://user@github.com/x.apk")));
        assertFalse(UpdateCheck.allowed(new URL("https://github.com:8443/x.apk")));
    }

    static void words(android.view.View v, List<android.widget.TextView> out) {
        if (v instanceof android.widget.TextView && v.isShown()) out.add((android.widget.TextView) v);
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) words(((android.view.ViewGroup) v).getChildAt(i), out);
    }
    static android.widget.TextView find(SettingsActivity a, String start) {
        List<android.widget.TextView> all = new ArrayList<>();
        words(a.findViewById(android.R.id.content), all);
        for (android.widget.TextView t : all) if (t.getText().toString().startsWith(start)) return t;
        return null;
    }

    /** Settings > Updates & About: the switch only in the household launcher; switching it on looks once, at once. */
    @Test public void settingsOffersTheSwitchOnlyInTheLauncher() throws Exception {
        assertEquals("each flavour's tests run as that app", BuildConfig.APPLICATION_ID, app.getPackageName());
        boolean launcher = Updates.offered(app.getPackageName());
        assertEquals(BuildConfig.APPLICATION_ID.equals(Updates.LAUNCHER), launcher);
        android.content.Intent open = new android.content.Intent(app, SettingsActivity.class).putExtra("category", SettingsActivity.ABOUT);
        try (var controller = org.robolectric.Robolectric.buildActivity(SettingsActivity.class, open).setup()) {
            SettingsActivity a = controller.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.widget.TextView sw = find(a, UpdatePage.SWITCH);
            assertEquals("the preview never shows Check for updates", launcher, sw != null);
            if (!launcher) return;
            assertFalse("off by default", ((android.widget.CheckBox) sw).isChecked());
            assertTrue(asked.isEmpty());
            answer = newer(UpdateCheck.installedCode(app) + 1);
            sw.performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(UpdateCheck.on(app));
            assertEquals("switching it on looks once", 1, asked.size());
            assertNotNull("the calm row says what is ready", find(a, "Unified TV 0.6 ("));
        }
    }

    void found(long code) {
        UpdateCheck.prefs(app).edit().putBoolean(Updates.ON, true).putString(Updates.FOUND_VERSION, "0.6").putLong(Updates.FOUND_CODE, code)
                .putString(Updates.FOUND_URL, "https://github.com/" + BuildConfig.UPDATE_REPOSITORY + "/releases/download/v/x.apk").putLong(Updates.FOUND_SIZE, 10).apply();
    }

    /** The page is told only once the download is over, and by then the row is a button again, never "Downloading…". */
    @Test public void installingIsOverBeforeThePageHearsTheWords() {
        found(UpdateCheck.installedCode(app) + 1);
        served = "not an APK at all".getBytes();
        List<Boolean> stillInstalling = new ArrayList<>();
        List<String> said = new ArrayList<>();
        UpdateCheck.install(app, w -> { stillInstalling.add(UpdateCheck.installing); said.add(w); });
        assertEquals(java.util.Collections.singletonList(false), stillInstalling);
        assertTrue(said.get(0), said.get(0).contains("isn't an Android app"));
        assertEquals("kept for the page even if Settings closed", said.get(0), UpdateCheck.prefs(app).getString(Updates.RESULT, ""));
    }

    static android.content.pm.PackageInfo signedBy(android.content.pm.Signature[] now, android.content.pm.Signature[] history) {
        android.content.pm.PackageInfo p = new android.content.pm.PackageInfo();
        android.content.pm.SigningInfo s = new android.content.pm.SigningInfo();
        org.robolectric.shadows.ShadowSigningInfo shadow = org.robolectric.shadow.api.Shadow.extract(s);
        shadow.setSignatures(now);
        if (history != null) shadow.setPastSigningCertificates(history);
        p.signingInfo = s;
        return p;
    }

    /** Read from SigningInfo as Android gives it: a rotated download's lineage holds the installed key, so it is the
     *  household's; read only the older way (no SigningInfo), both sides are read that way. */
    @SuppressWarnings("deprecation") @Test public void signingInfoIsReadWithItsLineage() {
        android.content.pm.Signature oldKey = new android.content.pm.Signature(new byte[]{1, 1, 1, 1}), newKey = new android.content.pm.Signature(new byte[]{2, 2, 2, 2}),
                stranger = new android.content.pm.Signature(new byte[]{3, 3, 3, 3});
        Updates.Signers download = UpdateCheck.signing(signedBy(new android.content.pm.Signature[]{newKey}, new android.content.pm.Signature[]{oldKey, newKey}));
        assertFalse(download.legacy);
        assertEquals(1, download.current.size());
        assertArrayEquals(newKey.toByteArray(), download.current.get(0));
        assertEquals("oldest first, the current key last", 2, download.lineage.size());
        Updates.Signers installedOld = UpdateCheck.signing(signedBy(new android.content.pm.Signature[]{oldKey}, null));
        assertTrue("the household's rotated key", Updates.trusted(download, installedOld));
        Updates.Signers strangers = UpdateCheck.signing(signedBy(new android.content.pm.Signature[]{newKey}, new android.content.pm.Signature[]{stranger, newKey}));
        assertFalse(Updates.trusted(strangers, installedOld));
        assertEquals(Updates.OTHER_KEY, Updates.refusal(Updates.LAUNCHER, 6, strangers, 5, installedOld, 10));

        android.content.pm.PackageInfo old = new android.content.pm.PackageInfo();
        old.signatures = new android.content.pm.Signature[]{oldKey};
        Updates.Signers legacy = UpdateCheck.signing(old);
        assertTrue("no SigningInfo: the older field, marked so", legacy.legacy);
        assertTrue(Updates.trusted(legacy, UpdateCheck.legacy(old)));
        assertTrue("nothing at all: empty", UpdateCheck.signing(new android.content.pm.PackageInfo()).empty());
        assertTrue(UpdateCheck.signing(null).empty());
    }

    @Test public void handingOverNeverClaimsAndroidIsAlreadyAsking() {
        assertFalse(UpdateCheck.HANDED.contains("will now ask"));
        assertTrue(UpdateCheck.HANDED.contains("Nothing installs until you confirm"));
    }

    /** Android's "needs your OK": opened at once while a Unified TV screen is in front, else a calm notification. */
    @Test public void theConfirmationOpensOnlyInFrontOtherwiseItIsANotification() {
        android.content.Intent confirm = new android.content.Intent("android.content.pm.action.CONFIRM_INSTALL");
        android.content.Intent answer = new android.content.Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(android.content.Intent.EXTRA_INTENT, confirm);
        org.robolectric.shadows.ShadowApplication shadow = org.robolectric.Shadows.shadowOf(app);
        android.app.NotificationManager nm = app.getSystemService(android.app.NotificationManager.class);
        try {
            UpdateInstallReceiver.front = () -> false;
            new UpdateInstallReceiver().onReceive(app, answer);
            assertNull("no screen opened from behind another app", shadow.getNextStartedActivity());
            List<android.app.Notification> posted = org.robolectric.Shadows.shadowOf(nm).getAllNotifications();
            assertEquals(1, posted.size());
            assertEquals(UpdateInstallReceiver.CONFIRM_TITLE, org.robolectric.Shadows.shadowOf(posted.get(0)).getContentTitle().toString());
            assertNotNull("pressing it opens Android's prompt", posted.get(0).contentIntent);
            String words = UpdateCheck.prefs(app).getString(Updates.RESULT, "");
            assertEquals(UpdateInstallReceiver.NOTIFIED, words);
            assertFalse("never says Android is asking when it isn't", words.contains("Android is asking"));

            UpdateInstallReceiver.front = () -> true;
            new UpdateInstallReceiver().onReceive(app, answer);
            android.content.Intent opened = shadow.getNextStartedActivity();
            assertNotNull("in front: Android's prompt opens at once", opened);
            assertEquals("android.content.pm.action.CONFIRM_INSTALL", opened.getAction());
            assertEquals(UpdateInstallReceiver.PROMPTED, UpdateCheck.prefs(app).getString(Updates.RESULT, ""));

            new UpdateInstallReceiver().onReceive(app, new android.content.Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED));
            assertTrue("answered: nothing left waiting to confirm", org.robolectric.Shadows.shadowOf(nm).getAllNotifications().isEmpty());
        } finally {
            UpdateInstallReceiver.front = OwnVpn::foreground;
        }
    }

    /** The "ready" notification in Kids: plain words to ask an adult, and nothing downloads. */
    @Test public void inKidsTheNotificationSaysAskAnAdult() {
        if (!Updates.offered(app.getPackageName())) return;   // the preview has no updates at all
        found(UpdateCheck.installedCode(app) + 1);
        app.getSharedPreferences("unified-tv-preview", 0).edit().putString(Profiles.PREF, Profiles.CHILD).commit();
        org.robolectric.shadows.ShadowToast.reset();
        android.content.Intent open = new android.content.Intent(app, SettingsActivity.class).putExtra("category", SettingsActivity.ABOUT).putExtra(UpdatePage.INSTALL, true);
        try (var controller = org.robolectric.Robolectric.buildActivity(SettingsActivity.class, open).setup()) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(UpdatePage.ASK_ADULT, org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertTrue("nothing downloaded", asked.isEmpty());
            assertFalse(UpdateCheck.installing);
        }
    }

    /** Switching Check for updates on is an adult setting: with a PIN set, nothing changes until it is typed. */
    @Test public void switchingItOnAsksTheAdultPinWhenOneIsSet() throws Exception {
        if (!Updates.offered(app.getPackageName())) return;
        app.getSharedPreferences("unified-tv-preview", 0).edit().putString("pin", Pins.record("2468")).commit();
        org.robolectric.shadows.ShadowAlertDialog.reset();
        android.content.Intent open = new android.content.Intent(app, SettingsActivity.class).putExtra("category", SettingsActivity.ABOUT);
        try (var controller = org.robolectric.Robolectric.buildActivity(SettingsActivity.class, open).setup()) {
            SettingsActivity a = controller.get();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.widget.CheckBox sw = (android.widget.CheckBox) find(a, UpdatePage.SWITCH);
            sw.performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse("not on before the PIN", UpdateCheck.on(app));
            assertFalse(sw.isChecked());
            assertTrue("nothing sent", asked.isEmpty());
            android.app.AlertDialog pin = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("the adult PIN is asked", pin);
            Pins.type(pin, "2468");
            assertTrue("on once the PIN is right", UpdateCheck.on(app));
            assertEquals("and it looks once, at once", 1, asked.size());
        }
    }

    @Test public void androidsAnswersArePlainWords() {
        assertEquals("Unified TV was updated. Your settings stayed.", UpdateInstallReceiver.words(PackageInstaller.STATUS_SUCCESS));
        assertEquals("The update was cancelled. Nothing changed.", UpdateInstallReceiver.words(PackageInstaller.STATUS_FAILURE_ABORTED));
        assertTrue(UpdateInstallReceiver.words(PackageInstaller.STATUS_FAILURE_CONFLICT).contains("doesn't match"));
        assertTrue(UpdateInstallReceiver.words(12345).contains("Nothing changed"));
    }
}
