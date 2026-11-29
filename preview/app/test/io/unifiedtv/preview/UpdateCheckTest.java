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

    @Test public void androidsAnswersArePlainWords() {
        assertEquals("Unified TV was updated. Your settings stayed.", UpdateInstallReceiver.words(PackageInstaller.STATUS_SUCCESS));
        assertEquals("The update was cancelled. Nothing changed.", UpdateInstallReceiver.words(PackageInstaller.STATUS_FAILURE_ABORTED));
        assertTrue(UpdateInstallReceiver.words(PackageInstaller.STATUS_FAILURE_CONFLICT).contains("doesn't match"));
        assertTrue(UpdateInstallReceiver.words(12345).contains("Nothing changed"));
    }
}
