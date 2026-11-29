package io.unifiedtv.preview;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Every app the TV's launchers list, read once and shared (efficiency pass for 2 GB TVs, AGENTS rule 5): Home, Apps,
 * Kids, Build My TV, the dock picker, AirPlay, Live TV and Amazon Music each used to ask Android for every launchable
 * app and load every label themselves, often several times per screen.
 *
 * Order: the TV (CATEGORY_LEANBACK_LAUNCHER) entries first, then the phone (CATEGORY_LAUNCHER) ones, each in Android's
 * own order, exactly as each of those loops asked. {@link Snapshot#all} keeps every entry, so each caller keeps its own
 * dedupe and filters (Unified TV itself, DockLabels names, the Live TV choices); {@link Snapshot#unique} is the first
 * entry per package.
 *
 * Kept until an app is installed, removed, changed or updated (a receiver registered by PreviewApp), and never longer
 * than {@link #MAX_AGE_MS} as a safety net (a broadcast missed, a language change). A snapshot whose query failed is
 * handed back but never kept, so the next look asks again. Holds the application context only (weakly), never an
 * Activity.
 */
final class LaunchableApps {
    private LaunchableApps() {}

    /** The safety net: a snapshot is read again after this long even with no package broadcast. */
    static final long MAX_AGE_MS = 30_000;

    /** One launcher entry and its label (Android's label, or the package name when it can't be read). */
    static final class App {
        final ResolveInfo info; final String pkg, label; final boolean leanback;
        App(ResolveInfo info, String label, boolean leanback) { this.info = info; this.pkg = info.activityInfo.packageName; this.label = label; this.leanback = leanback; }
    }

    /** One read of the TV's launchers. */
    static final class Snapshot {
        /** Every entry: TV launcher entries first, then phone launcher ones (a package may appear in both). */
        final List<App> all;
        /** A launcher query failed: the list may be incomplete ("unknown", never "not installed": AppCatalogue.reliable). */
        final boolean failed;
        final long at; final WeakReference<Context> app;
        private List<App> unique, leanback;
        Snapshot(List<App> all, boolean failed, long at, Context app) {
            this.all = Collections.unmodifiableList(all); this.failed = failed; this.at = at; this.app = new WeakReference<>(app);
        }
        /** The first entry per package, in the order above. */
        synchronized List<App> unique() {
            if (unique == null) { Set<String> seen = new HashSet<>(); List<App> out = new ArrayList<>(); for (App a : all) if (seen.add(a.pkg)) out.add(a); unique = Collections.unmodifiableList(out); }
            return unique;
        }
        /** The TV launcher entries only (CATEGORY_LEANBACK_LAUNCHER), in Android's order. */
        synchronized List<App> leanback() {
            if (leanback == null) { List<App> out = new ArrayList<>(); for (App a : all) if (a.leanback) out.add(a); leanback = Collections.unmodifiableList(out); }
            return leanback;
        }
    }

    /** The one place that asks Android; tests swap it to count or fail the queries. */
    interface Query { List<ResolveInfo> query(PackageManager pm, Intent intent); }
    static final Query ANDROID = (pm, intent) -> pm.queryIntentActivities(intent, 0);
    static volatile Query query = ANDROID;

    private static volatile Snapshot current;
    private static final AtomicInteger generation = new AtomicInteger();
    private static final Object LOCK = new Object();

    /** The launchable apps now: the kept snapshot while it is fresh, else read once (other callers wait for that read). */
    static Snapshot get(Context c) {
        Context app = c.getApplicationContext(); if (app == null) app = c;
        Snapshot s = current;
        if (fresh(s, app)) return s;
        synchronized (LOCK) {
            s = current;
            if (fresh(s, app)) return s;
            int gen = generation.get();
            s = load(app);
            // An app changed while reading: hand this read back, but don't keep it.
            if (!s.failed && gen == generation.get()) current = s;
            return s;
        }
    }
    /** The kept snapshot while it is fresh, else null; never reads the TV (a screen can draw at once when it has one). */
    static Snapshot kept(Context c) {
        Context app = c.getApplicationContext(); if (app == null) app = c;
        Snapshot s = current;
        return fresh(s, app) ? s : null;
    }
    /** Forgets the kept snapshot:the next look reads the TV again (package broadcasts; tests that install apps). */
    static void forget() { generation.incrementAndGet(); current = null; }

    private static boolean fresh(Snapshot s, Context app) {
        if (s == null || s.app.get() != app) return false;   // another process start (or another test's application)
        long age = SystemClock.uptimeMillis() - s.at;
        return age >= 0 && age < MAX_AGE_MS;
    }
    private static Snapshot load(Context app) {
        PackageManager pm = app.getPackageManager(); List<App> all = new ArrayList<>(); boolean failed = false; Query q = query;
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            List<ResolveInfo> found;
            try { found = q.query(pm, new Intent(Intent.ACTION_MAIN).addCategory(category)); } catch (RuntimeException e) { failed = true; continue; }
            if (found == null) continue;
            boolean leanback = Intent.CATEGORY_LEANBACK_LAUNCHER.equals(category);
            for (ResolveInfo r : found) {
                if (r == null || r.activityInfo == null || r.activityInfo.packageName == null) continue;
                String label;
                try { label = String.valueOf(r.loadLabel(pm)); } catch (RuntimeException e) { label = r.activityInfo.packageName; }
                all.add(new App(r, label, leanback));
            }
        }
        return new Snapshot(all, failed, SystemClock.uptimeMillis(), app);
    }

    /** Package changes forget the snapshot. Registered once by PreviewApp, on the application context. */
    static final BroadcastReceiver CHANGES = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { forget(); }
    };
    static void watch(Context app) {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED); f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED); f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        // System broadcasts still reach a receiver that isn't exported (Android 13+ asks for the flag).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(CHANGES, f, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(CHANGES, f);
    }
}
