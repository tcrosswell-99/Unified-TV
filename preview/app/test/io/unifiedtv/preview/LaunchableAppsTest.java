package io.unifiedtv.preview;

import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;
import java.time.Duration;
import java.util.*;
import static org.junit.Assert.*;

/**
 * Efficiency pass (2 GB TVs): one read of the TV's launchable apps, shared by every screen until an app changes (or 30 s
 * at most); TV launcher entries first, then phone ones; a failed read is reported and never kept; Apps reads once and an
 * edit reads nothing again. Both flavours run this class.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 30)
public class LaunchableAppsTest {
    private final List<String> asked = new ArrayList<>();
    private Context app() { return RuntimeEnvironment.getApplication(); }
    /** Counts every launcher query; {@code failing} makes that category's query throw. */
    private String failing;
    @Before public void count() {
        LaunchableApps.forget(); AmazonMusic.rescan();
        app().getSharedPreferences(HouseholdSettings.PREFS, 0).edit().clear().commit();
        LaunchableApps.query = (pm, intent) -> {
            String category = intent.getCategories().iterator().next(); asked.add(category);
            if (category.equals(failing)) throw new RuntimeException("the TV's package service failed");
            return LaunchableApps.ANDROID.query(pm, intent);
        };
        AppsActivity.testWorker = Runnable::run;
    }
    @After public void reset() { LaunchableApps.query = LaunchableApps.ANDROID; LaunchableApps.forget(); AppsActivity.testWorker = null; failing = null; }

    private void install(String pkg, String label, String... categories) {
        ShadowPackageManager pm = Shadows.shadowOf(app().getPackageManager());
        for (String category : categories) {
            ComponentName c = new ComponentName(pkg, pkg + (category.equals(Intent.CATEGORY_LAUNCHER) ? ".Phone" : ".Tv"));
            ActivityInfo info = pm.addActivityIfNotPresent(c); info.nonLocalizedLabel = label;
            IntentFilter f = new IntentFilter(Intent.ACTION_MAIN); f.addCategory(category);
            try { pm.addIntentFilterForActivity(c, f); } catch (Exception e) { throw new AssertionError(e); }
        }
    }
    private static final String TV = Intent.CATEGORY_LEANBACK_LAUNCHER, PHONE = Intent.CATEGORY_LAUNCHER;
    private static List<String> packages(List<LaunchableApps.App> apps) { List<String> out = new ArrayList<>(); for (LaunchableApps.App a : apps) out.add(a.pkg); return out; }

    @Test public void oneReadServesEveryScreen() {
        install("com.waxrain.airplaydmr", "AirPin", TV); install("com.example.clock", "Clock", PHONE);
        LaunchableApps.Snapshot first = LaunchableApps.get(app());
        assertEquals("one query per launcher category", Arrays.asList(TV, PHONE), asked);
        assertSame("kept and reused", first, LaunchableApps.get(app()));
        assertEquals("com.waxrain.airplaydmr", AirPlayReceiver.installed(app()));
        LiveTvProtection.livePackage(app()); HouseholdSettings.installedPackages(app()); AmazonMusic.packages(app()); MusicActivity.find(app());
        HouseholdSettings.dock(app(), "tcl");
        assertEquals("AirPlay, Live TV, the dock, Amazon Music and Music read nothing more", 2, asked.size());
        assertSame(LaunchableApps.get(app()), LaunchableApps.kept(app()));
    }

    @Test public void aPackageChangeForgetsTheSnapshot() {
        LaunchableApps.get(app()); assertEquals(2, asked.size());
        assertNull(AirPlayReceiver.installed(app()));
        install("com.waxrain.airplaydmr", "AirPin", TV);
        assertEquals("no broadcast yet: still the kept snapshot", 2, asked.size());
        for (String action : new String[]{Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED, Intent.ACTION_PACKAGE_CHANGED, Intent.ACTION_PACKAGE_REPLACED}) {
            int before = asked.size(); LaunchableApps.get(app()); assertEquals(action + ": kept before", before, asked.size());
            app().sendBroadcast(new Intent(action, Uri.parse("package:com.waxrain.airplaydmr")));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(action + ": forgotten", LaunchableApps.kept(app()));
            LaunchableApps.get(app()); assertEquals(action + ": read again", before + 2, asked.size());
        }
        assertEquals("the new app is seen", "com.waxrain.airplaydmr", AirPlayReceiver.installed(app()));
    }

    @Test public void readAgainAfterThirtySecondsAtMost() {
        LaunchableApps.get(app());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LaunchableApps.MAX_AGE_MS - 1000));
        LaunchableApps.get(app()); assertEquals(2, asked.size());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000));
        assertNull(LaunchableApps.kept(app()));
        LaunchableApps.get(app()); assertEquals("the safety net", 4, asked.size());
    }

    @Test public void tvEntriesComeFirstThenPhoneEntries() {
        install("com.example.phoneonly", "Phone only", PHONE); install("com.example.both", "Both", PHONE, TV); install("com.example.tvonly", "TV only", TV);
        LaunchableApps.Snapshot s = LaunchableApps.get(app());
        boolean phoneSeen = false;
        for (LaunchableApps.App a : s.all) { if (!a.leanback) phoneSeen = true; else assertFalse("every TV entry before any phone entry", phoneSeen); }
        assertTrue(packages(s.leanback()).containsAll(Arrays.asList("com.example.both", "com.example.tvonly")));
        assertFalse(packages(s.leanback()).contains("com.example.phoneonly"));
        List<String> unique = packages(s.unique());
        assertEquals("each package once", new HashSet<>(unique).size(), unique.size());
        assertTrue(unique.indexOf("com.example.both") < unique.indexOf("com.example.phoneonly"));
        for (LaunchableApps.App a : s.unique()) if (a.pkg.equals("com.example.both")) { assertTrue("by its TV entry", a.leanback); assertEquals("Both", a.label); }
        assertEquals("both entries kept in all", 2, Collections.frequency(packages(s.all), "com.example.both"));
    }

    @Test public void aFailedReadIsReportedAndNeverKept() {
        install("com.example.tvonly", "TV only", TV);
        failing = PHONE;
        LaunchableApps.Snapshot s = LaunchableApps.get(app());
        assertTrue(s.failed); assertTrue("what was read is kept in the answer", packages(s.all).contains("com.example.tvonly"));
        assertFalse("Build My TV: unknown, never \"not installed\"", AppCatalogue.reliable(s.failed, s.all.size()));
        assertNull("never kept", LaunchableApps.kept(app()));
        try { LiveTvProtection.livePackage(app()); fail("Live TV never guesses from part of the list"); } catch (IllegalStateException expected) { }
        failing = null;
        LaunchableApps.Snapshot again = LaunchableApps.get(app());
        assertFalse(again.failed); assertEquals("read again", 6, asked.size());
        assertTrue(AppCatalogue.reliable(again.failed, again.all.size()));
    }

    @Test public void roomDefaultsByMaker() {
        SharedPreferences p = app().getSharedPreferences(HouseholdSettings.PREFS, 0);
        assertEquals(android.os.Build.MANUFACTURER.toLowerCase(Locale.ROOT).contains("sony") ? "sony" : "tcl", HouseholdSettings.room(p));
        p.edit().putString("room", "frame").commit();
        assertEquals("frame", HouseholdSettings.room(p));
    }

    // --- Apps: one read, art at the tile's size, and an edit redraws only what changed
    private static View described(View v, String start) {
        CharSequence d = v.getContentDescription(); if (d != null && d.toString().startsWith(start)) return v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { View f = described(((ViewGroup) v).getChildAt(i), start); if (f != null) return f; }
        return null;
    }
    private static android.widget.Button button(View v, String text) {
        if (v instanceof android.widget.Button && ((android.widget.Button) v).getText().toString().equals(text)) return (android.widget.Button) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { android.widget.Button b = button(((ViewGroup) v).getChildAt(i), text); if (b != null) return b; }
        return null;
    }
    @Test public void appsReadsOnceAndAnEditRedrawsOnlyItsTile() {
        app().getSharedPreferences(HouseholdSettings.PREFS, 0).edit().putString("dock", "netflix,library").commit();
        install("com.example.clock", "Clock", TV); install("com.example.radio", "Radio", PHONE);
        try (ActivityController<AppsActivity> c = Robolectric.buildActivity(AppsActivity.class).setup()) {
            AppsActivity a = c.get(); View root = a.findViewById(android.R.id.content);
            assertEquals("one read for the whole grid", 2, asked.size());
            ViewGroup clock = (ViewGroup) described(root, "Clock"); assertNotNull(clock); View radio = described(root, "Radio"); assertNotNull(radio);
            android.widget.ImageView art = (android.widget.ImageView) clock.getChildAt(0);
            if (art.getDrawable() != null) {
                assertTrue("drawn once at the tile's size", art.getDrawable() instanceof android.graphics.drawable.BitmapDrawable);
                assertTrue(((android.graphics.drawable.BitmapDrawable) art.getDrawable()).getBitmap().getHeight() <= Math.round(72 * a.getResources().getDisplayMetrics().density));
            }
            clock.performLongClick(); assertTrue(a.sideOpen());
            button(root, "Add to Home").performClick();
            assertFalse(a.sideOpen());
            assertEquals("Clock, on Home. Hold OK for options.", described(root, "Clock").getContentDescription().toString());
            assertSame("the same tile, not a new grid", clock, described(root, "Clock"));
            assertSame(radio, described(root, "Radio"));
            assertTrue("focus back on it", clock.isFocused());
            TextView name = (TextView) clock.getChildAt(1); assertEquals("Clock  ·  On Home", name.getText().toString());
            assertEquals("an edit reads nothing again", 2, asked.size());
        }
    }
    @Test public void appsDrawsAtOnceFromAFreshSnapshotAndWaitsOtherwise() {
        install("com.example.clock", "Clock", TV);
        java.util.List<Runnable> queued = new ArrayList<>(); AppsActivity.testWorker = queued::add;
        try (ActivityController<AppsActivity> c = Robolectric.buildActivity(AppsActivity.class).setup()) {
            View root = c.get().findViewById(android.R.id.content);
            assertNull("nothing read on the main thread", described(root, "Clock")); assertEquals(0, asked.size());
            assertTrue(words(root).contains(AppPickerActivity.LOOKING));
            queued.remove(0).run(); Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(described(root = c.get().findViewById(android.R.id.content), "Clock"));
            assertFalse(words(root).contains(AppPickerActivity.LOOKING));
        }
        queued.clear();
        try (ActivityController<AppsActivity> c = Robolectric.buildActivity(AppsActivity.class).setup()) {
            assertNotNull("the kept snapshot: drawn at once", described(c.get().findViewById(android.R.id.content), "Clock"));
            assertEquals(2, asked.size());
        }
    }
    @Test public void appsReadsAgainWhenAnAppWasRemovedMeanwhile() {
        install("com.example.clock", "Clock", TV); install("com.example.radio", "Radio", TV);
        try (ActivityController<AppsActivity> c = Robolectric.buildActivity(AppsActivity.class).setup()) {
            View root = c.get().findViewById(android.R.id.content); assertNotNull(described(root, "Radio"));
            c.pause().stop();
            // Radio uninstalled while Apps was hidden (from App information): the TV no longer lists it.
            LaunchableApps.Query before = LaunchableApps.query;
            LaunchableApps.query = (pm, intent) -> { List<android.content.pm.ResolveInfo> out = new ArrayList<>(before.query(pm, intent));
                out.removeIf(r -> r.activityInfo.packageName.equals("com.example.radio")); return out; };
            LaunchableApps.CHANGES.onReceive(app(), new Intent(Intent.ACTION_PACKAGE_REMOVED, android.net.Uri.parse("package:com.example.radio")));
            c.restart().resume(); Shadows.shadowOf(Looper.getMainLooper()).idle();
            root = c.get().findViewById(android.R.id.content);
            assertNull("the removed app's tile is gone", described(root, "Radio"));
            assertNotNull(described(root, "Clock"));
        }
    }
    private static String words(View v) { StringBuilder b = new StringBuilder(); if (v instanceof TextView) b.append(((TextView) v).getText()).append('\n'); if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) b.append(words(((ViewGroup) v).getChildAt(i))); return b.toString(); }
}
