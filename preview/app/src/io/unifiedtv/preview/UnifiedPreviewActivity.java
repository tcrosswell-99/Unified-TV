package io.unifiedtv.preview;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Unified TV visual preview, deliberately NOT registered as Android's HOME activity.
 *
 * First milestone: neutral/coastal Home, brand-aware focus atmosphere, readable glass dock,
 * installed-app picker, remote-only pin/reorder/remove and saved per-device shortcuts.
 * No Ring, VPN tunnel control, cleanup, NAS or voice capabilities are claimed by this preview.
 */
public final class UnifiedPreviewActivity extends Activity {
    private Preview surface;
    private android.net.ConnectivityManager.NetworkCallback vpnWatcher;
    @Override protected void onStart(){super.onStart();if(safe)return;LocalDiscovery.prefetch(this);AirPlayReceiver.now(this,()->{if(surface!=null)surface.postInvalidate();});VpnGate.invalidate();vpnWatcher=VpnGate.watch(this,()->{if(surface!=null)surface.invalidate();});VpnGate.listen(()->{if(surface!=null)surface.postInvalidate();});
        OwnVpn.listen(ownVpn);   // OD-29: the shield follows Unified TV's own VPN at once; a failure is said in plain words
        getSharedPreferences(HouseholdSettings.PREFS,0).registerOnSharedPreferenceChangeListener(livePreview);
        TurnOn.sync(this);}   // OD-23: the "when the TV turns on" watcher follows its switch (and a permission given from a computer)
    @Override protected void onStop(){getSharedPreferences(HouseholdSettings.PREFS,0).unregisterOnSharedPreferenceChangeListener(livePreview);VpnGate.unwatch(this,vpnWatcher);vpnWatcher=null;VpnGate.listen(null);OwnVpn.unlisten(ownVpn);super.onStop();}
    private OwnVpn.Phase ownSeen=OwnVpn.Phase.OFF;
    private final Runnable ownVpn=()->{if(surface==null)return;OwnVpn.Phase now=OwnVpn.phase();
        if(now!=ownSeen&&now==OwnVpn.Phase.FAILED&&OwnVpn.problem()!=null)surface.say(OwnVpn.problem());
        ownSeen=now;surface.refreshUtilities();surface.invalidate();};
    /**
     * SET-GLASS-09 / GLASS-04: Settings is a translucent sheet over Home, so Home is paused, not stopped, and stays on
     * screen. While Home can be seen (started), an appearance change saved by Settings (or by a timed preview going back)
     * is re-applied here at once: the dock, labels, light, pill and clock repaint in place, and nothing moves or re-lays
     * out (HomePreview says what each key needs). Held strongly: Android keeps these listeners only weakly. Stopped (another
     * full-screen app in front), Home ignores changes and refreshes everything in onResume as before.
     */
    private final SharedPreferences.OnSharedPreferenceChangeListener livePreview=(p,key)->{if(surface!=null)surface.preview(key);};
    private final Handler idleHandler = new Handler(Looper.getMainLooper());
    /** Idle on Home: the Wallpaper (spec 33; artwork by default), or with Wallpaper off, the owner's gallery if one is set. */
    private boolean wallpaperOn() { return !WallpaperPolicy.OFF.equals(WallpaperPolicy.source(getSharedPreferences("unified-tv-preview",0).getString("wallpaperSource",null))); }
    private final Runnable gallery = () -> {
        if (wallpaperOn()) { startActivity(new Intent(this, WallpaperActivity.class)); return; }
        try { if (new Vault(this).read("gallery").optJSONArray("images") != null)
            startActivity(new Intent(this, GalleryActivity.class)); } catch (Exception ignored) {}
    };
    @Override public void onUserInteraction() { super.onUserInteraction(); idleHandler.removeCallbacks(gallery); if (safe) return;
        if (surface != null && surface.layer != null) surface.layer.input();   // the light wakes from an idle rest
        int minutes = wallpaperOn() ? WallpaperPolicy.idle(getSharedPreferences("unified-tv-preview",0).getInt("wallpaperIdle",-1)) : 5;
        if (minutes > 0) idleHandler.postDelayed(gallery, minutes * 60_000L); }
    @Override protected void onResume() { super.onResume(); if (safe) return; onUserInteraction(); if(surface!=null){surface.refresh();if(surface.layer!=null)surface.layer.resume();}
        LiveTvGuard.stop(this);
        Launch.returned(this);   // a visit (AirPin, NordVPN) that closed at once inside our task opens on its own instead
        guarded();
        homeReport();
    }
    /**
     * Settings brought Home back after Android's Home choice (DefaultHome.backHome): say what Android recorded, once the
     * choice has had a moment to apply. Nothing is said, or changed, when Home opens any other way.
     */
    private void homeReport(){
        if(surface==null||!getIntent().getBooleanExtra(DefaultHome.REPORT,false))return;getIntent().removeExtra(DefaultHome.REPORT);
        surface.home();DefaultHome.settle(this,s->{if(surface!=null)surface.info(DefaultHome.words(s),6000L);});
    }
    /** The Kids app guard brought Home back: say why, briefly and kindly, with the dock as it was. */
    private void guarded(){
        if(surface==null||!getIntent().hasExtra("kidsGuard"))return;String app=getIntent().getStringExtra("kidsGuard");getIntent().removeExtra("kidsGuard");
        surface.home();surface.info((app==null||app.isEmpty()?"That app":app)+" isn't on the Kids list. Ask an adult.");
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); if (safe) return;
        homeCheck(intent.hasCategory(Intent.CATEGORY_HOME));   // OD-28: the Home button check after taking over Home
        // As the chosen Home: the Home button lands on the main screen with the same app still in focus (spec 28.3).
        // OD-23: brought forward when the TV turned on: the same main screen as the Home button (TurnOn).
        if ((intent.hasCategory(Intent.CATEGORY_HOME) || intent.getBooleanExtra(TurnOn.EXTRA, false)) && surface != null) surface.home();
        // The Live TV app was just chosen from a Live TV route (AppPickerActivity): carry on into Live TV, through the one gate.
        if (intent.getBooleanExtra(AppPickerActivity.OPEN_LIVE, false) && surface != null) { intent.removeExtra(AppPickerActivity.OPEN_LIVE); surface.openLive(); } }
    // (A return from the Kids app guard arrives here too and is explained in onResume.)
    @Override protected void onPause() { idleHandler.removeCallbacks(gallery); if(surface!=null)surface.pause(); super.onPause(); }


    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // OD-28: Home stopped twice within a minute of starting while it holds the TV's Home: a safe screen, never a loop.
        if (HomeSafety.needed(this)) { safe = true; setContentView(HomeSafety.view(this, () -> HomeTakeoverActivity.open(this, false), () -> { HomeSafety.reset(this); recreate(); })); return; }
        HomeSafety.started(this);
        HouseholdSettings.ensure(this);   // before Home writes anything: an earlier install keeps exactly what it had
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        surface = new Preview(this);
        // Back to front: the compositor-moved app light, then Home itself (transparent where the light shows through).
        AmbientLayer layer = new AmbientLayer(this);
        android.widget.FrameLayout stack = new android.widget.FrameLayout(this);
        stack.addView(layer); stack.addView(surface);
        setContentView(stack);
        surface.layer = layer; surface.aim(surface.currentScene(), false);
        homeCheck(getIntent().hasCategory(Intent.CATEGORY_HOME));
        // Household alerts set up but not running (a force-stop, crash or update ended them): started again, off the main thread.
        HouseholdService.ensure(this);
    }
    /** HomeSafety's safe screen is showing instead of Home: nothing of Home runs, and Back stays on it. */
    private boolean safe;
    /** OD-28 "Press the Home button on your remote now": Home tells the check it came to the front, and says the result. */
    private void homeCheck(boolean byHome){String w=HomeTakeover.homeShown(this,byHome);if(w!=null&&surface!=null){surface.home();surface.info(w,6000L);}}

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (hasWindowFocus() && surface != null && surface.key(event)) return true;
        return super.dispatchKeyEvent(event);
    }
    /** Back that reaches Android's own handling (the window not yet focused): Home's own Back, never Android's finish. */
    @Override public void onBackPressed() { if (safe) return; if (surface != null) { surface.key(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)); return; } super.onBackPressed(); }
    /** HRC-03: said once, the first time Back is pressed on the main screen of the launcher app. */
    static final String BACK_HINT = "backHint", STAYS_OPEN = "Unified TV stays open. To use the TV's own Home screen, press Home.";

    /**
     * Memory pass (owner's TCL, 25 October 2026): Home hidden or memory short gives back what it can rebuild. Hidden
     * (UI_HIDDEN or worse): the light's groups and pictures, the title scenes and shelf posters; seen but short
     * (RUNNING_LOW or worse): every light group and scene except the one on screen. The app-wide caches are trimmed by
     * PreviewApp. Nothing the household sees changes: what is dropped is made again when needed.
     */
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (surface != null && level >= TRIM_MEMORY_RUNNING_LOW) surface.trim(level >= TRIM_MEMORY_UI_HIDDEN);
    }

    @Override protected void onDestroy() {
        idleHandler.removeCallbacksAndMessages(null);
        if (surface != null) surface.close();
        super.onDestroy();
    }

    /** The neutral scene's bundled picture (decoded off the main thread: Preview.reloadCoast). */
    static final String COAST = "unified-preview-coast.png";
    /** Tests only: runs on the thread that decodes the coast picture, just before it does (null: nothing). */
    static volatile java.util.function.Consumer<Thread> coastDecodeForTests;

    private static final class Item {
        final String id, name, pkg;
        final int top, bottom;
        /** The app's icon: resolved only for tiles placed on the dock (Preview.icon), never for every installed app. */
        Drawable icon;
        /** For a dock tile without a mark of its own (DockGlyphs.app): its Android TV banner, else a high-density icon. */
        Drawable banner, crisp;
        Item(String id, String name, String pkg, int top, int bottom, Drawable icon) {
            this.id = id; this.name = name; this.pkg = pkg;
            this.top = top; this.bottom = bottom; this.icon = icon;
        }
    }

    private static final class Preview extends View {
        private static final int W = 1920, H = 1080;
        private static final int WHITE = HomePaint.WHITE;
        private static final int MUTED = HomePaint.MUTED;
        private static final long HOLD_MS = 550, BG_FADE_MS = 400, SHELF_MS = 320, TITLE_MS = 160, TILE_MS = 185;
        private Activity activity;
        private final SharedPreferences prefs;
        private final Handler handler = new Handler(Looper.getMainLooper());
        /** Home's stateless drawing (text, glass, cards, the notice, the badge, the pill's glyphs) and its reused paints. */
        private final HomePaint hp = new HomePaint();
        private final Paint paint = hp.paint, outline = hp.outline, type = hp.type, icon = hp.icon;
        private final RectF rect = hp.rect;
        private final Path glyph = hp.glyph;
        private final List<Item> installed = new ArrayList<>();
        private final List<Item> dock = new ArrayList<>();
        /** The profile's dock size (DockCapacity: 6 or 8) and the saved tiles beyond it, kept in order but not shown. */
        private int capacity = DockCapacity.DEFAULT;
        private final List<String> overflow = new ArrayList<>();
        private List<Item> beforeMove;
        private Bitmap coast;
        private int index = -1, appIndex = 0, menuIndex = 0, lifted = -1;
        /**
         * Focus is on the first empty dock place (owner's Sony, run 106): the "+" tile, "Add an app"; OK chooses an app for
         * that place (AppPickerActivity). Only the first empty place takes focus, as places fill from the left; {@code index}
         * stays on the last tile meanwhile.
         */
        private boolean blank = false;
        /** The part of this view that is on the screen, in px (DockCapacity.visible); measured on layout, never per frame. */
        private float visLeft = 0, visRight = -1;
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            android.graphics.Rect frame = new android.graphics.Rect(); int[] at = new int[2];
            try { getWindowVisibleDisplayFrame(frame); getLocationOnScreen(at); } catch (RuntimeException e) { frame.setEmpty(); }
            float[] v = DockCapacity.visible(at[0], getWidth(), frame.left, frame.right); visLeft = v[0]; visRight = v[1];
        }
        /** Where the dock's places go on this view (DockCapacity.fit): inside the screen at any size, density or shape. */
        DockCapacity.Fit dockFit(int places) {
            float right = visRight < 0 ? getWidth() : visRight;
            DockCapacity.Fit f = fitNow;   // worked out again only when the size, the visible part or the places change, never per frame
            if (f == null || f.places != places || fitW != getWidth() || fitH != getHeight() || fitL != visLeft || fitR != right) {
                fitNow = f = DockCapacity.fit(places, getWidth(), getHeight(), visLeft, right); fitW = getWidth(); fitH = getHeight(); fitL = visLeft; fitR = right;
            }
            return f;
        }
        private DockCapacity.Fit fitNow; private int fitW, fitH; private float fitL, fitR;
        /** Whether there is an empty place for focus to land on. */
        private boolean roomForMore() { return dock.size() < capacity; }
        /** The focused dock place: a tile, or the first empty place. */
        private int focusedPlace() { return blank ? dock.size() : index; }
        /** Focus from a saved place: the first empty place when that is what was saved and it is still empty. */
        private void focusFrom(int saved) {
            blank = !dock.isEmpty() && saved == dock.size() && roomForMore();
            index = dock.isEmpty() ? -1 : Math.max(0, Math.min(dock.size() - 1, saved));
        }
        private boolean apps = false, menu = false, moving = false;
        /**
         * The utility pill (owner, 25 October 2026; v3.4.4 UX-UTILITY, NAV-02): a single Up from the dock focuses its first
         * icon; Left/Right move across it; OK opens the focused utility directly (no menu); Down or Back returns to the same
         * tile. Which icons, in what order: HomeUtilities, from the household's Navigation & Shortcuts setting.
         */
        private boolean header = false; private int headerIndex = 0;
        /**
         * SET-010: on a fresh install in Adults, once, the guided setup opens over Home (the Settings sidebar: Home stays
         * visible and still underneath). Back or "Skip the guided setup" closes it; it never comes back by itself, and
         * Settings > Updates & About > Guided setup runs it again. It replaces the earlier one-off Build My TV card
         * (UX-BUILD-01): Build My TV is now the setup's "Your apps" step and stays in Settings > Apps & Shortcuts. An
         * earlier install that already saw the card, or has a dock of its own, isn't asked.
         */
        private void offerOnce() {
            if (!FirstRun.shouldStart(prefs)) return;
            HubBuilder.markOffered(prefs); FirstRun.start(activity, null);
        }
        private List<String> pill = HomeUtilities.DEFAULT;
        /** Read on refresh, not per frame: AirPin LITE's package (null if absent) and whether NordVPN is installed. */
        private String airPin; private boolean nordVpn;
        /** The household's clock and the alarm switch, refreshed each minute and on return to Home. */
        private java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        private java.time.format.DateTimeFormatter clockFormat = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        private boolean alarmsOff;
        private void household() {
            zone = HouseholdSettings.zone(activity); clockFormat = HouseholdSettings.clock(activity);
            alarmsOff = AlarmWatch.homeNotice(prefs.getBoolean(AlarmWatch.SHOWN, true), prefs.getBoolean(AlarmWatch.STOPPED, false));
            team = FixtureFeed.team(activity); track = FixtureFeed.track(activity);
            matchNow();
        }
        /**
         * The pill again. AirPin LITE comes from the same scan as the dock (scanInstalled: by its own name, in the order
         * AirPlayReceiver.installed reads them), not a second walk of every launchable app; Launch recognises a visit to it
         * by the package recorded here.
         */
        private void utilities() {
            airPin = scannedAirPin; if (airPin != null) AirPlayReceiver.packageSeen = airPin;
            nordVpn = false; for (Item x : installed) if (LiveTvProtection.NORDVPN.equals(x.pkg)) nordVpn = true;
            // OD-29: the shield is there with NordVPN's app installed, or once Unified TV can run NordVPN itself.
            List<String> next = HomeUtilities.items(HomeUtilities.order(prefs.getString(HomeUtilities.PREF, "")), airPin != null, nordVpn || OwnVpn.saved(activity));
            headerIndex = HomeUtilities.keep(pill, headerIndex, next); pill = next;
        }
        private String labels() { return DockLabels.value(prefs.getString(DockLabels.key(Profiles.current(prefs)), DockLabels.FOCUSED_ONLY)); }
        private boolean okDown, held;
        private long focusAt, fadeAt;
        // Spec 32 and module 05: every scene follows focus at once and crossfades in 400 ms (200 ms Lightweight, none with
        // Reduce motion); a title whose artwork is still decoding fades from the neutral scene to its own when it arrives.
        // The scene is an app id, "poster:<id>" or "neutral".
        private final Backdrops backdrops = new Backdrops();
        /** The compositor-moved app light behind this view (set by the activity); null in tests without it. */
        AmbientLayer layer;
        /** Points the light behind Home at this app; Lightweight hides it and the cached still frames are drawn instead. */
        void aim(String key, boolean animate) {
            if (layer == null) return;
            layer.setVisibility(light() ? GONE : VISIBLE);
            if (!light() && app(key)) layer.show(lightKey(key), animate && fadeMs() > 0);
            layer.drift(drifting());
        }
        private String scene = "neutral", formerScene = null, sceneTitle = "";
        private long titleAt = 0;
        private boolean titleHidden = false;
        // Spec 4.6: Down raises a row of the household's own titles within Home; Up/Back return to the same app.
        private boolean shelf = false, postersLoading = false, libraryReady = false, libraryKnown = false;
        private long shelfAt = 0, postersAt = 0;
        private int posterIndex = 0;
        private List<HomeShelf.Poster> posters = new ArrayList<>();
        private final java.util.Map<String, Bitmap> posterArt = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
        private final java.util.concurrent.ExecutorService shelfWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        /**
         * Owner's TCL, build run 99: the row's one line (the background job's progress while the list is made, or why there
         * are no posters: HomeShelf.line), worked out off the main thread or from the job's status, never per frame.
         * {@code shelfHint}: focus is on the no-key line (Up from the row), where OK opens Settings' Film posters step.
         */
        private String shelfLine = "", shelfUdn = ""; private boolean postersOn, shelfHint;
        private int shelfFound = -1, shelfPass = -1; private long shelfReloadAt;
        private final Runnable libraryJob = this::libraryJobChanged;
        /** The title whose backdrop is asked for once focus has settled (SPEC 7.4, 135 ms). */
        private HomeShelf.Poster backdropFor;
        private final Runnable backdropLater = this::askBackdropNow;
        private String message = "";
        private long messageUntil = 0;
        private long inputEvent;
        /**
         * Spec 7: the household team's fixtures (FixtureFeed: TheSportsDB by default, API-Football with the household's own
         * key, or the Home Assistant calendar, each with its own
         * refresh rules); the card itself is worked out each minute from them. No team and no calendar: no card.
         */
        private List<Fixtures.Fixture> fixtures = new ArrayList<>();
        private Fixtures.Team team; private org.json.JSONObject track = new org.json.JSONObject();
        /**
         * The matchday card, worked out when its inputs change (the minute, the fixtures, the household's clock and team:
         * clockTick, the fixture callback, household()) and drawn as it is, never worked out per frame.
         */
        private FixturePolicy.Card match; private long matchMinute = -1;
        private void matchNow() { match = FixturePolicy.first(fixtures, java.time.Instant.now(), zone, clockFormat, team, track); matchMinute = System.currentTimeMillis() / 60_000L; }
        /** The card for this minute: again only when the minute has moved on since (Home paused under a sheet has no tick). */
        private FixturePolicy.Card matchday() { if (System.currentTimeMillis() / 60_000L != matchMinute) matchNow(); return match; }
        private long fixtureFetched;
        private final java.util.concurrent.ExecutorService fixtureWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
        private void fixture(){
            long now=System.currentTimeMillis();if(now-fixtureFetched<300000)return;fixtureFetched=now;
            try{fixtureWorker.execute(()->{
                List<Fixtures.Fixture> found;try{found=FixtureFeed.refresh(activity.getApplicationContext());}catch(Exception e){found=new ArrayList<>();}   // unreachable: the last read, never a guess
                final List<Fixtures.Fixture> result=found;final org.json.JSONObject moved=FixtureFeed.track(activity);handler.post(()->{fixtures=result;track=moved;matchNow();invalidate();});
            });}catch(java.util.concurrent.RejectedExecutionException ignored){}
        }
        private final Runnable hold = () -> {
            if (okDown && !held) {
                held = true;
                if (header) { if (onShield()) VpnActivity.open(activity); return; }   // OD-29: hold OK on the shield: the VPN page
                if (!blank && index >= 0 && index < dock.size()) { EditLock.ask(activity, () -> { menuNow = menuFor(dock.get(index)); menu = true; menuIndex = 0; invalidate(); }); }
            }
        };
        private final Runnable clockTick = new Runnable() {
            @Override public void run() {
                household();
                invalidate();
                fixture();
                AirPlayReceiver.refresh(activity, Preview.this::postInvalidate);
                casting();
                handler.postDelayed(this, toNextMinute());
            }
        };
        private final Runnable commitFocus = () -> {
            if (apps || menu || moving) return;
            if (shelf) {
                if (shelfHint) commitScene("neutral", Posters.ROW_HINT);
                else if (posterIndex < posters.size()) { HomeShelf.Poster p = posters.get(posterIndex); commitScene("poster:" + p.id, p.label()); askBackdrop(p); }
                else commitScene("neutral", !libraryKnown ? "Your Films & TV" : libraryReady ? "View all your films and TV" : Profiles.kids(getContext()) ? "Ask an adult to choose Kids folders" : "Set up Your Films & TV");
            } else if (blank) commitScene("neutral", DockLabels.ADD_LABEL);
            else if (index >= 0 && index < dock.size()) commitScene(dock.get(index).id, dock.get(index).name);
            else commitScene("neutral", "");
        };

        /** One dissolve at a time; a new commit mid-dissolve keeps whichever scene is most visible, so nothing jumps. */
        private void commitScene(String key, String title) {
            long now = SystemClock.uptimeMillis();
            boolean fading = fadeAt != 0 && now - fadeAt < fadeMs();
            if (!key.equals(scene)) {
                if (!(fading && (now - fadeAt) < fadeMs() / 2 && formerScene != null)) formerScene = scene;
                scene = key; fadeAt = fadeMs() == 0 ? 0 : now; aim(key, true);
                // A4: the glass screens' scene, kept in memory as focus moves; written once when Home pauses (pause()).
                if (!key.startsWith("poster:")) MaterialScene.scene(this, lightKey(key));
            }
            // The dock's title, halo and light change together (spec 32.6); a title's name waits for its scene.
            sceneTitle = title; titleHidden = false; titleAt = now + (fadeMs() == 0 || app(key) ? 0 : fadeMs() / 3);
            speak(title);
            invalidate();
        }
        /**
         * Spec 4.11: Home is one drawn view, so a screen reader hears the focused item by name (and its place in the
         * dock) whenever focus settles. Only when accessibility is on; nothing is announced otherwise.
         */
        private String spoken = "";
        private void speak(String title) {
            android.view.accessibility.AccessibilityManager am = (android.view.accessibility.AccessibilityManager) getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null || !am.isEnabled() || title == null || title.isEmpty()) return;
            String words = title;
            if (header && headerIndex >= 0 && headerIndex < pill.size()) words = HomeUtilities.label(pill.get(headerIndex), OwnVpn.shieldWords(), AirPlayReceiver.ready, AirPlayReceiver.checking()) + (onShield() ? ". Press OK to connect or disconnect; hold OK for the VPN page." : ". Press OK.");
            else if (!shelf && blank) words = DockLabels.ADD_LABEL + ", empty place " + (dock.size() + 1) + " of " + capacity + ". Press OK to choose an app.";
            else if (!shelf && index >= 0 && index < dock.size()) words = title + ", " + (index + 1) + " of " + dock.size() + ". Hold OK to edit.";
            else if (shelf) words = title + (posterIndex < posters.size() ? ", " + (posterIndex + 1) + " of " + posters.size() : "");
            if (words.equals(spoken)) return;
            spoken = words; setContentDescription(words); announceForAccessibility(words);
        }
        /**
         * Rule 5: the settings Home reads as it draws, read once instead of on every frame (and the TV's maker never worked
         * out per frame). Read again on every return to Home (refresh) and whenever any saved setting changes while Home
         * can be seen (preview, before it decides what the change needs), so a change still shows at once.
         */
        private boolean highContrast, lightweight, reduceMotion, opaque, oled; private float textScale = 1;
        /** Counts snapshots, so what is worked out from them (lightKey, the glass's scene) is worked out again after one. */
        private int snapGen;
        private void snapshot() {
            highContrast = prefs.getBoolean("highContrast", false); lightweight = prefs.getBoolean("lightweight", false);
            reduceMotion = prefs.getBoolean("reduceMotion", false); opaque = prefs.getBoolean("opaque", false);
            oled = "sony".equals(HouseholdSettings.room(prefs));
            textScale = Accessibility.scale(prefs); snapGen++;
        }
        private boolean calm() { return reduceMotion; }
        private long lastKey = SystemClock.uptimeMillis();
        /** OLED care applies in the Sony room (spec 2, TV-SONY). */
        private boolean oledRoom() { return oled; }
        private float oledDim(long now) { return oledRoom() ? DayMood.oledDim(now - lastKey) : 0; }
        private boolean light() { return lightweight; }
        private long fadeMs() { return calm() ? 0 : light() ? 200 : BG_FADE_MS; }
        private static boolean app(String key) { return !key.equals("neutral") && !key.startsWith("poster:"); }
        /**
         * SET-022: an app scene's light as the household set it (the app's own colours or neutral, standard or subtle). The
         * last two answers are kept until the next snapshot, so drawing asks the preferences nothing and makes no string.
         */
        private String lightKey(String key) {
            if (!app(key)) return key;
            if (lightGen != snapGen) { lightIn0 = lightIn1 = null; lightGen = snapGen; }
            if (key.equals(lightIn0)) return lightOut0;
            if (key.equals(lightIn1)) return lightOut1;
            String out = AmbientMesh.lightId(key, prefs);
            lightIn1 = lightIn0; lightOut1 = lightOut0; lightIn0 = key; lightOut0 = out; return out;
        }
        private String lightIn0, lightOut0, lightIn1, lightOut1; private int lightGen = -1;
        /** The clock changes on the minute: the next tick lands just after it, not up to a minute late. */
        private static long toNextMinute() { return 60_000L - System.currentTimeMillis() % 60_000L + 50; }
        /** onTrimMemory: see the activity's. Posters and scenes come back from Posters' disk cache when the shelf next opens. */
        void trim(boolean hidden) {
            if (layer != null) layer.trim(hidden);
            backdrops.trim(hidden ? null : scene);
            // The neutral scene's picture (1672 x 941: about 6 MB decoded, 3 MB on a 2 GB TV) is drawn only for the neutral
            // scene: hidden Home lets it go, and refresh() reads it again off the main thread (the calm fallback meanwhile).
            if (hidden) { posterArt.clear(); tileLayouts.clear(); postersAt = 0; coast = null; coastAt = 0; this.hidden = true; }
        }
        /** Trimmed while hidden (UI_HIDDEN or worse) and not shown since: a coast picture landing now is let go at once. */
        private boolean hidden;
        /**
         * Start-up from standby (owner-approved, rule 5): the neutral scene's picture is never decoded on the main thread.
         * Home's first frame is drawn at once on the calm fallback (the illustrated gradient used whenever there is no
         * picture: never an unrelated image), the picture is decoded on the shelf worker at the screen's size (Images; 16
         * bits a pixel on a 2 GB TV, MemoryBudget) and then fades in over the scene's crossfade time (none with Reduce
         * motion). The glass's neutral frame is made again from it (MaterialScene's wallpaper version).
         */
        private boolean coastLoading, closed;
        /** When the picture arrived, for its fade-in (0: shown fully). */
        private long coastAt;
        private void reloadCoast() {
            if (coast != null || coastLoading) return;
            coastLoading = true;
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int sw = Math.max(dm.widthPixels, dm.heightPixels), sh = Math.min(dm.widthPixels, dm.heightPixels);
            if (sw <= 0 || sh <= 0) { sw = W; sh = H; }
            final int w = sw, h = sh; final boolean low = MemoryBudget.get(activity).opaque565(), small = !MaterialScene.hasWallpaper();
            final android.content.res.AssetManager assets = activity.getAssets();
            try { shelfWorker.execute(() -> { Bitmap b = null, thumb = null;
                java.util.function.Consumer<Thread> watch = coastDecodeForTests; if (watch != null) watch.accept(Thread.currentThread());
                try (InputStream in = assets.open(COAST)) { b = Images.decode(Streams.read(in), w, h, low, true); if (b != null && small) thumb = MaterialScene.small(b); }
                catch (Exception | OutOfMemoryError ignored) { /* the calm fallback stays: it is the safe offline picture */ }
                Bitmap loaded = b, scaled = thumb;
                handler.post(() -> {
                    coastLoading = false;
                    if (closed) { if (loaded != null) loaded.recycle(); return; }
                    // Home was hidden and trimmed while this decoded: keep nothing and make no frames (memory pass);
                    // refresh() decodes it again when Home is next shown.
                    if (hidden) { if (loaded != null) loaded.recycle(); if (scaled != null && scaled != loaded) scaled.recycle(); return; }
                    if (loaded != null && coast == null) {
                        coast = loaded; coastAt = fadeMs() == 0 ? 0 : SystemClock.uptimeMillis();
                        if (scaled != null && !MaterialScene.hasWallpaper()) MaterialScene.wallpaperSmall(scaled);
                    }
                    warm(); invalidate();   // the neutral frame, now from the picture (or from the mesh if it couldn't be read)
                }); });
            } catch (java.util.concurrent.RejectedExecutionException e) { coastLoading = false; }
        }
        /**
         * Slow drifting light (spec 32.1): on by default; off with reduced motion, lightweight rendering, a still background,
         * or the TV's own animations switched off (respected, and explained once in plain words: stillOnce()).
         */
        private boolean drifting() { return AmbientLayer.stillReason(prefs.getBoolean("stillBackground", false), calm(), light(), AmbientLayer.tvAnimations()) == null; }
        /** The TV's own animations are off: say once, kindly, why Home's light stays still and where that is changed. */
        private void stillOnce() {
            if (AmbientLayer.tvAnimations() || calm() || light() || prefs.getBoolean("stillBackground", false) || prefs.getBoolean("stillExplained", false)) return;
            prefs.edit().putBoolean("stillExplained", true).apply(); info(AmbientLayer.TV_ANIMATIONS_OFF, 9000L);
        }
        /**
         * A focus move: the tile answers at once, the old title steps back, and the scene's crossfade starts straight away
         * (module 05 single focus timing contract, NAV-04: no settle delay; the former 135 ms wait before a title's scene is
         * gone). Posted rather than run inline only so that several keys handled in one go commit once, to the last.
         */
        private void moved() {
            focusAt = SystemClock.uptimeMillis(); titleHidden = true;
            handler.removeCallbacks(commitFocus); handler.post(commitFocus);
        }

        Preview(Activity a) {
            super(a);
            activity = a;
            prefs = a.getSharedPreferences("unified-tv-preview", Context.MODE_PRIVATE);
            setFocusable(true);
            setFocusableInTouchMode(true);
            snapshot();
            // First, so the picture decodes on the shelf worker while the dock is read here; the first frame never waits.
            reloadCoast();
            scanInstalled();
            loadDock();
            household(); utilities();
            handler.postDelayed(clockTick, toNextMinute());
            int saved = prefs.getInt("focus", 0);
            focusFrom(saved);
            if(index>=0&&!blank){scene=dock.get(index).id;sceneTitle=dock.get(index).name;}
            MaterialScene.scene(this,lightKey(scene));prefs.edit().putString("scene",lightKey(scene)).apply();
            warm();   // the dock's frames now; the neutral one once the coast picture has arrived (reloadCoast)
            builtFrom = LaunchableApps.kept(activity); builtDock = prefs.getString("dock", null); builtProfile = Profiles.current(prefs); fresh = true;
            offerOnce();
            setContentDescription("Unified TV Home. Left and Right choose apps. Up reaches the utilities and Settings. Down reveals your films and TV. Hold OK to edit.");
        }

        /**
         * Start-up (rule 5): Android resumes Home straight after creating it, before its first frame. That first refresh
         * would read every launchable app, fetch the dock's icons and banners and queue the same frame warm-up a second
         * time, all for what the constructor has just read. It is skipped only while nothing can have changed: no pause
         * since, the same kept list of apps (LaunchableApps), the same saved dock and the same profile. Every later return
         * to Home reads everything again, as before.
         */
        private boolean fresh; private LaunchableApps.Snapshot builtFrom; private String builtDock, builtProfile;
        private boolean justBuilt() {
            return fresh && builtFrom != null && builtFrom == LaunchableApps.kept(activity)
                    && java.util.Objects.equals(builtDock, prefs.getString("dock", null)) && java.util.Objects.equals(builtProfile, Profiles.current(prefs));
        }
        void refresh() {
            hidden=false;   // shown again: the coast picture is wanted (and decoded again if it was let go)
            snapshot();
            handler.removeCallbacks(clockTick);handler.postDelayed(clockTick,toNextMinute());reloadCoast();
            fixtureFetched=0;fixture();
            if(moving)goBack();
            boolean again=!justBuilt();fresh=false;
            if(again){installed.clear();dock.clear();scanInstalled();loadDock();}
            household();utilities();
            if(again)warm();
            focusFrom(prefs.getInt("focus",0));
            if(!shelf){scene=index<0||blank?"neutral":dock.get(index).id;sceneTitle=blank?DockLabels.ADD_LABEL:index<0?"":dock.get(index).name;titleHidden=false;titleAt=0;}
            aim(scene,false);
            // Back from elsewhere: the job may have moved on (or finished) while Home was away and not listening.
            LibraryCollector.get(activity).listen(libraryJob);libraryJobChanged();
            formerScene=null;fadeAt=0;if(shelf)loadPosters(false);offerOnce();stillOnce();airPlayFollowUps();backToGear();invalidate();
        }
        /** Back from AirPin (opened from Unified TV): check AirPlay again a few times while its service starts (AirPlayReceiver). */
        private final Runnable airPlayCheck = () -> { AirPlayReceiver.now(activity, Preview.this::postInvalidate); invalidate(); };
        private void airPlayFollowUps() {
            if (!AirPlayReceiver.takeReturn()) return;
            handler.removeCallbacks(airPlayCheck); for (long ms : AirPlayReceiver.FOLLOW_UP_MS) handler.postDelayed(airPlayCheck, ms);
        }
        /**
         * SET-GLASS-09: one saved setting changed (key null: all of them) while Home can be seen, usually under the Settings
         * sheet. Only what that setting touches is re-applied, in place: focus stays on the same tile or icon, the dock keeps
         * its geometry (a new dock size is drawn, not laid out), and nothing animates that the setting doesn't animate.
         */
        void preview(String key) {
            snapshot();   // every key, before HomePreview decides what it needs: what Home reads as it draws is never stale
            int what = HomePreview.of(key);
            if (what == HomePreview.NONE || (savingDock && what == HomePreview.DOCK)) return;   // Home's own save: nothing to preview
            if (what == HomePreview.DOCK || what == HomePreview.ALL) reloadDock();
            if (what == HomePreview.PILL || what == HomePreview.ALL) utilities();
            if (what == HomePreview.CLOCK || what == HomePreview.ALL) household();
            if (what == HomePreview.LIGHT || what == HomePreview.ALL) {
                if (layer != null) layer.previewChange();   // drifts behind the sheet for a while as a live preview
                aim(scene, false);
                if (app(scene)) { MaterialScene.scene(this, lightKey(scene)); prefs.edit().putString("scene", lightKey(scene)).apply(); }   // the glass screens follow (SET-022)
                warm();   // Lightweight on: the dock's still frames, made off the UI thread
                if (fadeMs() == 0) { fadeAt = 0; formerScene = null; }   // Reduce motion mid-dissolve: the new scene, at once
            }
            invalidate();
        }
        /** The household's dock again (another size, profile or list), keeping focus on the same app where it is still there. */
        private void reloadDock() {
            if (moving) goBack();
            String focused = index >= 0 && index < dock.size() ? dock.get(index).id : null;
            dock.clear(); loadDock(); warm();
            int at = -1; for (int i = 0; i < dock.size(); i++) if (dock.get(i).id.equals(focused)) at = i;
            index = dock.isEmpty() ? -1 : at >= 0 ? at : Math.max(0, Math.min(dock.size() - 1, index));
            if (blank && (at >= 0 || !roomForMore())) blank = false;   // the empty place was filled (or the dock shrank)
            if (at < 0 && !shelf && !blank) { scene = index < 0 ? "neutral" : dock.get(index).id; sceneTitle = index < 0 ? "" : dock.get(index).name; aim(scene, false); }
        }
        /** True while Home writes its own dock, so its listener doesn't reload what it has just saved. */
        private boolean savingDock;
        /** GLASS-02 / SET-GLASS-06: Settings was opened from the pill's gear, so closing it returns focus to the gear. */
        private boolean settingsFromGear;
        /** Back from Settings (onResume): focus on the gear again, wherever the pill now has it. */
        private void backToGear() {
            if (!settingsFromGear) return;
            settingsFromGear = false;
            int gear = pill.indexOf(HomeUtilities.SETTINGS);
            if (gear < 0 || menu || moving) return;
            if (shelf) { shelf = false; shelfAt = 0; }
            header = true; headerIndex = gear; speak(sceneTitle);
        }
        void home() {
            settingsFromGear = false;   // the Home button lands on the dock (spec 28.3), even from Settings
            handler.removeCallbacks(hold); okDown = false; held = false; menu = false; apps = false; header = false;
            if (moving) goBack();
            if (shelf) { shelf = false; shelfAt = 0; }
            messageUntil = 0; moved(); invalidate();
        }
        String currentScene() { return scene; }
        void pause() {
            fresh = false;   // the next return to Home reads everything again
            LibraryCollector.get(activity).unlisten(libraryJob); handler.removeCallbacks(backdropLater); handler.removeCallbacks(libraryJob);
            if (layer != null) layer.pause();
            handler.removeCallbacks(clockTick);handler.removeCallbacks(commitFocus);handler.removeCallbacks(airPlayCheck);
            handler.removeCallbacks(hold); okDown=false;held=false;
            if(moving) goBack();
            // A4: the scene, kept in memory while focus moved, is written once here with the focus (one write, not one per
            // move): Home pauses before any other screen opens and reads it.
            SharedPreferences.Editor save=prefs.edit().putInt("focus",Math.max(0,focusedPlace()));
            String lit=MaterialScene.scene();if(lit!=null)save.putString("scene",lit);
            save.apply();
        }
        void close() {
            closed = true;
            fixtureWorker.shutdownNow();shelfWorker.shutdownNow();LibraryCollector.get(activity).unlisten(libraryJob);
            handler.removeCallbacksAndMessages(null);
            handler.removeCallbacks(hold);
            handler.removeCallbacks(commitFocus);
            handler.removeCallbacks(clockTick);
            if (coast != null) { coast.recycle(); coast = null; }
            MaterialScene.release(this);
        }

        private void scanInstalled() {
            // One shared read of the TV's launchers (LaunchableApps: TV entries first, then phone ones).
            Set<String> seen = new HashSet<>(); String air = null;
            for (LaunchableApps.App a : LaunchableApps.get(activity).all) {
                String pkg = a.pkg, label = a.label;
                boolean listed = !pkg.equals(activity.getPackageName()) && seen.add(pkg);
                // AirPin LITE by its own name, from every entry in AirPlayReceiver.installed's order (an entry the dock skips too).
                if (air == null && AirPlayReceiver.isAirPin(label)) air = pkg;
                if (!listed) continue;
                label = DockLabels.shown(pkg, label);   // ITVX and Freeview Play by their service names
                // A1: no icon here. Every return to Home scans every launchable app; only the dock's few tiles need one (icon()).
                installed.add(new Item(pkg, label, pkg, 0xFF323E53, 0xFF161D2D, null));
            }
            scannedAirPin = air;
            Collections.sort(installed, Comparator.comparing(it -> it.name.toLowerCase(Locale.ROOT)));
            List<Item> defaults=new ArrayList<>();
            for(String id:DockPolicy.KNOWN) defaults.add(defaultItem(id));
            defaults.add(defaultItem(DockPolicy.LIBRARY));
            if(Build.MANUFACTURER.toLowerCase(Locale.ROOT).contains("sony")) defaults.add(defaultItem("xbox"));
            if(prefs.getString("room","").equals("frame")) defaults.add(defaultItem("tvplus"));
            Set<String> canonical=new HashSet<>();for(Item item:defaults)if(item.pkg!=null)canonical.add(item.pkg);
            installed.removeIf(item->canonical.contains(item.pkg));installed.addAll(0,defaults);
        }
        /** AirPin LITE's package as the last scan found it (null if absent): the pill and the casting check read this. */
        private String scannedAirPin;
        /** For tests: how many app icons have been fetched from Android (a seam: only dock tiles are ever asked for). */
        int iconLoads;
        /** A dock tile's app icon, fetched once for the tile when it is placed (loadDock). */
        private void icon(Item item) {
            if (item.icon != null || item.pkg == null) return;
            iconLoads++;
            try { item.icon = activity.getPackageManager().getApplicationIcon(item.pkg); } catch (Exception ignored) {}
        }

        /** {package: name} of the installed apps (read on refresh, not per frame). */
        private java.util.Map<String, String> launchable() { java.util.Map<String, String> out = new java.util.HashMap<>(); for (Item x : installed) if (x.pkg != null) out.put(x.pkg, x.name); return out; }

        private Item installedMatch(String[] exact, String query) {
            for (String pkg : exact) for (Item x : installed) if (pkg.equals(x.pkg)) return x;
            for (Item x : installed) if (x.name.toLowerCase(Locale.ROOT).contains(query)) return x;
            return null;
        }

        private Item favourite(String id, String label, String[] packages, String query, int c1, int c2) {
            Item found = installedMatch(packages, query);
            return new Item(id, label, found == null ? null : found.pkg, c1, c2,
                    found == null ? null : found.icon);   // null until the tile is placed (loadDock: icon())
        }

        private Item defaultItem(String id) {
            switch (id) {
                // Owner, 25 October 2026: SmartTube is the household's YouTube, so its tile is named and drawn as YouTube.
                // Run 106 (owner's Sony): named SmartTube, with its own mark, when YouTube's own app is installed too.
                case "smartutube": return favourite(id, DockLabels.name("smartutube", youtube()),
                        DockPolicy.packages("smartutube"), "smarttube",
                        0xFF45434A, 0xFF1E1E27);
                case "netflix": return favourite(id, "Netflix",
                        DockPolicy.packages("netflix"), "netflix", 0xFF28242B, 0xFF07090C);
                case "disney": return favourite(id, "Disney+",
                        DockPolicy.packages("disney"), "disney", 0xFF15356F, 0xFF071128);
                case "bbc": return favourite(id, "BBC",
                        DockPolicy.packages("bbc"), "iplayer",
                        0xFF494A51, 0xFF25262A);
                case "live": return new Item(id, "Live TV", null, 0xFF6D45A3, 0xFF27194F, null);
                case "music": return favourite(id, "Music",
                        DockPolicy.packages("music"), "amazon music",
                        0xFFE85C75, 0xFF8E2548);
                case "xbox": return new Item(id, "Xbox", null, 0xFF14783F, 0xFF07351E, null);
                case "tvplus": return new Item(id, "Samsung TV Plus", null, 0xFF154477, 0xFF07192F, null);
                case DockPolicy.LIBRARY: return new Item(id, "Library", null, 0xFF3A4A60, 0xFF141B27, null);
                default:
                    for (Item x : installed) if (x.id.equals(id)) return x;
                    return null;
            }
        }

        private void loadDock() {
            String room = HouseholdSettings.room(prefs);
            // Never edited: suggestions from the apps on this TV (SET-011). Edited: exactly the household's list.
            String saved=prefs.contains("dock")?prefs.getString("dock",""):null;List<String> suggested=new ArrayList<>();
            if(saved==null){Set<String> pkgs=new HashSet<>();for(Item x:installed)if(x.pkg!=null)pkgs.add(x.pkg);suggested=DockPolicy.suggest(room,pkgs,!LiveTvProtection.livePackage(activity).isEmpty());}
            // UX-DOCK-08: this profile's 6 or 8 places; tiles past them (the other profile's larger dock, or an earlier
            // install's longer list) stay saved in order but off this Home, and are written back unchanged by saveDock.
            capacity=DockCapacity.get(prefs,Profiles.current(prefs));overflow.clear();youtubeHere=youtube();
            for(String id:DockPolicy.order(room,saved,suggested)) {
                if(dock.size()>=capacity){overflow.add(id);continue;}
                Item item=defaultItem(id);if(item!=null){dock.add(item);icon(item);art(item);}
            }
            backdrops.places(capacity);
        }
        /**
         * A2 (rule 5, the TCL): after the dock loads, the frames its places will need are made on the shelf worker, off the
         * UI thread, and kept on it (MaterialScene's and Backdrops' caches are filled on the UI thread only): each tile's
         * frosted glass, the neutral scene's (the empty place and the films row), and in Lightweight each tile's still
         * scene. A focus move then never renders a mesh or a blur on the UI thread. Only what is missing is made.
         */
        private void warm() {
            List<String> frosts = new ArrayList<>();
            // The neutral frame is made from the coast picture: while that is still decoding, it waits for it (reloadCoast).
            if (!coastLoading || MaterialScene.hasWallpaper()) frosts.add("neutral");
            for (Item x : dock) frosts.add(lightKey(x.id));
            MaterialScene.Warm frost = MaterialScene.warm(frosts);
            List<String> stills = new ArrayList<>();
            if (light()) for (Item x : dock) { String k = lightKey(x.id); if (!stills.contains(k) && !backdrops.hasApp(k)) stills.add(k); }
            if (frost == null && stills.isEmpty()) return;
            try { shelfWorker.execute(() -> {
                if (frost != null) frost.render();
                Bitmap[] made = new Bitmap[stills.size()]; for (int i = 0; i < made.length; i++) made[i] = Backdrops.still(stills.get(i));
                handler.post(() -> { if (frost != null) frost.keep(); for (int i = 0; i < made.length; i++) backdrops.keepApp(stills.get(i), made[i]); });
            }); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
        }
        /** Whether YouTube's own app is installed (SmartTube is then named and drawn as itself: DockLabels). */
        private boolean youtube() { for (Item x : installed) for (String p : DockLabels.YOUTUBE_APPS) if (p.equals(x.pkg)) return true; return false; }
        /** youtube() as of the last dock load: read per frame, so never worked out per frame. */
        private boolean youtubeHere;
        /** The tile's mark (DockLabels.glyph). */
        private String glyphOf(Item item) {
            boolean yt = youtubeHere;
            String g = DockLabels.glyph(item.pkg != null && !DockPolicy.canonical(item.pkg).equals(item.id) ? item.pkg : item.id, yt);
            return "mono".equals(g) && item.pkg != null ? DockLabels.glyph(item.pkg, yt) : g;
        }
        /**
         * A dock tile without a mark of its own fills its tile (owner's Sony: a 35 %-wide icon was too small): its Android TV
         * banner, else its icon fetched at a high density so it stays sharp when drawn large (DockGlyphs.app). Only for the
         * few tiles on the dock, once per load, never per frame.
         */
        private void art(Item item) {
            if (item.pkg == null || item.banner != null || item.crisp != null || !"mono".equals(glyphOf(item))) return;
            PackageManager pm = activity.getPackageManager();
            try { Intent e = pm.getLeanbackLaunchIntentForPackage(item.pkg); if (e != null && e.getComponent() != null) item.banner = pm.getActivityBanner(e.getComponent()); } catch (Exception ignored) {}
            try { if (item.banner == null) item.banner = pm.getApplicationBanner(item.pkg); } catch (Exception ignored) {}
            if (item.banner != null) return;
            try { android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(item.pkg, 0);
                if (ai.icon != 0) item.crisp = pm.getResourcesForApplication(ai).getDrawableForDensity(ai.icon, android.util.DisplayMetrics.DENSITY_XXXHIGH, null); } catch (Exception ignored) {}
        }

        private void saveDock() {
            StringBuilder out = new StringBuilder();
            for (Item item : dock) {
                if (out.length() != 0) out.append(',');
                out.append(item.id);
            }
            for (String id : overflow) { if (out.length() != 0) out.append(','); out.append(id); }
            savingDock = true;
        try { prefs.edit().putString("dock", out.toString()).putInt("focus", index).apply(); } finally { savingDock = false; }
        }

        boolean key(KeyEvent e) {
            if(e.getAction()==KeyEvent.ACTION_DOWN){inputEvent=e.getEventTime();boolean dimmed=oledDim(SystemClock.uptimeMillis())>0;lastKey=SystemClock.uptimeMillis();if(dimmed)invalidate();}
            int code = e.getKeyCode();
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT &&
                code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN &&
                code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER &&
                code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_MENU) return false;
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                if (down && e.getRepeatCount() == 0) {
                    okDown = true;
                    held = false;
                    handler.removeCallbacks(hold);
                    if (!moving && !menu && !shelf && (!header || onShield())) handler.postDelayed(hold, HOLD_MS);
                } else if (!down) {
                    handler.removeCallbacks(hold);
                    if (okDown && !held && !e.isCanceled()) confirm();
                    okDown = false;
                    held = false;
                }
                return true;
            }
            if (!down) return true;
            // A long Back is one Back: the repeats it sends never step further out (HRC-03).
            if (code == KeyEvent.KEYCODE_BACK && e.getRepeatCount() > 0) return true;
            handler.removeCallbacks(hold);
            if (shelf) {
                if (shelfHint) {   // on the no-key line above the row
                    if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_UP) { shelfHint = false; closeShelf(); }
                    else if (code == KeyEvent.KEYCODE_DPAD_DOWN) { shelfHint = false; moved(); }
                    invalidate(); return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP && keyLineShown()) { shelfHint = true; moved(); }
                else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_UP) closeShelf();
                else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int next = Math.max(0, Math.min(posters.size(), posterIndex + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)));
                    if (next != posterIndex) { posterIndex = next; shelfMoved = true; moved(); announceForAccessibility(posterIndex < posters.size() ? posters.get(posterIndex).title : "View all"); }
                }
                invalidate(); return true;
            }
            if (header) {
                if (code == KeyEvent.KEYCODE_MENU && onShield()) { VpnActivity.open(activity); return true; }   // OD-29: Menu on the shield, as holding OK
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_DOWN) { header = false; moved(); }
                else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int next = HomeUtilities.step(headerIndex, code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, pill.size());
                    if (next != headerIndex) { headerIndex = next; speak(sceneTitle); }
                }
                invalidate(); return true;
            }
            if (code == KeyEvent.KEYCODE_BACK) { goBack(); return true; }
            // Menu opens every app directly (there is no Home menu any more: NAV-02).
            if (code == KeyEvent.KEYCODE_MENU) { if (!moving && !menu) activity.startActivity(new Intent(activity, AppsActivity.class)); return true; }
            if (menu) { int n = menuNow.length;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) menuIndex = (menuIndex + n - 1) % n;
                else if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) menuIndex = (menuIndex + 1) % n;
                invalidate(); return true; }
            if (moving) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) shift(-1);
                else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) shift(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) { if (!pill.isEmpty()) { header = true; headerIndex = HomeUtilities.landing(pill); speak(sceneTitle); } }
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN) openShelf();
            else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (!dock.isEmpty()) {
                    int delta = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                    // Right from the last tile reaches the first empty place, if there is one; Left from it, the last tile.
                    if (blank) { if (delta < 0) { blank = false; index = dock.size() - 1; announceForAccessibility(dock.get(index).name); moved(); } }
                    else if (delta > 0 && index == dock.size() - 1 && roomForMore()) { blank = true; announceForAccessibility(DockLabels.ADD_LABEL); moved(); }
                    else {
                        index = index < 0 ? 0 : Math.max(0, Math.min(dock.size() - 1, index + delta));
                        announceForAccessibility(dock.get(index).name);
                        moved();
                    }
                }
            }
            invalidate();
            return true;
        }

        private void confirm() {
            if (shelf) { if (shelfHint) openKeySetting(); else openEntry(); return; }
            if (header) { if (headerIndex >= 0 && headerIndex < pill.size()) utility(pill.get(headerIndex)); invalidate(); return; }
            if (menu) {
                menu = false;
                // OD-27: the Music tile's menu starts with the real Amazon Music app; the edit choices follow as before.
                int pick = menuNow == MUSIC_MENU ? menuIndex - 1 : menuIndex;
                if (pick < 0) { String pkg = AmazonMusic.installed(activity); String why = pkg == null ? "Amazon Music isn't installed on this TV" : Launch.open(activity, pkg, AmazonMusic.NAME); if (why != null && !why.isEmpty()) info(why); }
                else if (pick == 0) { moving = true; beforeMove = new ArrayList<>(dock); lifted = index; }
                // Replace with another app: the same picker as an empty place; the choice takes this tile's place.
                else if (pick == 1 && index >= 0 && index < dock.size()) AppPickerActivity.place(activity, index, dock.get(index).id);
                else if (pick == 2 && index >= 0 && index < dock.size()) {
                    // Removing never uninstalls; the app stays in Apps and can be added back.
                    String name = dock.get(index).name; dock.remove(index); saveDock();
                    index = dock.isEmpty() ? -1 : Math.min(index, dock.size() - 1); moved(); info(name + " removed from Home");
                } else if (pick == 3 && index >= 0 && index < dock.size()) {
                    Item item = dock.get(index); if (item.pkg != null) Launch.info(activity, item.pkg); else info(item.name + " is a Unified TV shortcut");
                }

            } else if (moving) {
                moving = false; lifted = -1; beforeMove = null; saveDock(); info("Home layout saved");

            } else if (blank || dock.isEmpty()) {
                // An empty place: choose an app for exactly this place (adult PIN in Kids, as every Home edit).
                // The saved list may hold ids Home doesn't show (an app since uninstalled), so the picker is told which shown
                // tile the new one follows, never a position in the saved list (review of a615a38).
                int place = dock.size(); String after = dock.isEmpty() ? null : dock.get(dock.size() - 1).id;
                EditLock.ask(activity, () -> AppPickerActivity.empty(activity, place, after));
            } else if (index >= 0 && index < dock.size()) launch(dock.get(index));
            else info("Add apps to Home from Settings > Apps & Shortcuts");
            invalidate();
        }

        private void shift(int delta) {
            int other = index + delta;
            if (other < 0 || other >= dock.size()) return;
            Collections.swap(dock, index, other);
            index = lifted = other;
            invalidate();
        }

        private void goBack() {
            handler.removeCallbacks(hold);
            if (menu) menu = false;
            else if (moving) {
                moving = false; lifted = -1;
                if (beforeMove != null) {
                    String currentId = dock.get(index).id;
                    dock.clear(); dock.addAll(beforeMove);
                    index = 0;
                    for (int i = 0; i < dock.size(); i++) if (dock.get(i).id.equals(currentId)) index = i;
                }
                beforeMove = null;
            } else if (apps) apps = false;
            // At the main screen. The launcher app never leaves on Back (HRC-03; owner's TCL, run 93: Back took him to the
            // TV's old Home while Unified TV wasn't the chosen Home): focus goes back to the first tile. The preview is an
            // ordinary app that can never be the Home screen, so Back leaves it as any TV app does (owner, 25 October).
            else if (DefaultHome.available(activity)) stayHome();
            else { activity.finish(); return; }
            invalidate();
        }
        /**
         * Back at the main screen of the launcher app: the first tile, and the first time only (while the TV's own Home
         * is still the Home button's), one short line saying how to reach the TV's own Home.
         */
        private void stayHome() {
            if (!dock.isEmpty() && (index != 0 || blank)) { index = 0; blank = false; announceForAccessibility(dock.get(0).name); moved(); }
            if (prefs.getBoolean(BACK_HINT, false) || DefaultHome.isDefault(activity)) return;
            prefs.edit().putBoolean(BACK_HINT, true).apply(); info(STAYS_OPEN, 6000L);
        }

        /** OD-29: focus is on the VPN shield in the top row. */
        private boolean onShield() { return header && headerIndex >= 0 && headerIndex < pill.size() && HomeUtilities.VPN.equals(pill.get(headerIndex)); }
        /** The flag beside the shield: Unified TV's own VPN's server country, else NordVPN's app's (from its notice). */
        private String shieldCountry() { String own = OwnVpn.country(); return own != null ? own : OwnVpn.phase() == OwnVpn.Phase.OFF ? NordCountry.shown(NordCountry.code, VpnGate.current()) : null; }
        /** OwnVpn's listener: a plain line under the header (a failure to connect). */
        void say(String words) { info(words, 6000L); }
        /** The pill again (the shield appears once a NordVPN key is saved). */
        void refreshUtilities() { utilities(); }
        /** OK on a pill icon opens it directly (UX-UTILITY-03): AirPin LITE, NordVPN, voice, or Settings. */
        private void utility(String id) {
            switch (id) {
                // OD-30: a panel only, never AirPin. Ready: how to connect. Not ready: Check again or Start AirPin now (AirPlayStart).
                case HomeUtilities.AIRPLAY: { String error = AirPlayStart.press(activity, airPin); if (error != null && !error.isEmpty()) info(error); break; }
                // OD-29: one press connects or disconnects Unified TV's own VPN (no key yet: the phone step, said in one line).
                case HomeUtilities.VPN: OwnVpn.press(activity); break;
                case HomeUtilities.VOICE: activity.startActivity(new Intent(activity, VoiceActivity.class)); break;
                default: {
                    Runnable open = () -> { settingsFromGear = true; activity.startActivity(new Intent(activity, SettingsActivity.class)); };
                    // Kids with no PIN on record (only if the record itself was lost): EditLock would do nothing, leaving the
                    // gear dead and Kids a trap. Settings opens, its own changes still behind EditLock, so Profiles & Family
                    // can return to Adults as Profiles.rule allows (NAV-02: never a dead focus).
                    if (EditLock.child(activity) && prefs.getString("pin", "").isEmpty()) open.run(); else EditLock.ask(activity, open);
                    break;
                }
            }
        }
        private void launch(Item item) {
            if(DockPolicy.LIBRARY.equals(item.id)){Launch.library(activity);return;}
            // SET-BUILD-10: the shared Music tile opens the profile's chosen Music app (Build My TV), still through Launch; with
            // nothing chosen, it opens Music (or Now Playing for Amazon Music) as before.
            if("music".equals(item.id)){
                // OD-27: while Amazon Music is playing or paused, the tile is its remote (Now Playing, not the app); when
                // Amazon Music is the chosen Music app, the tile opens Music (play by name, Play on). Hold for the app itself.
                // A chosen Music app other than Amazon Music always opens, even with Amazon Music paused (HubBuilder.musicTile).
                MusicSessions.Source src=MusicSessions.source;
                String chosen=HubBuilder.musicPackage(prefs,Profiles.current(prefs),launchable());
                boolean amazonChosen=chosen!=null&&AmazonMusic.packages(activity).contains(chosen);
                boolean amazonSession=(chosen==null||amazonChosen)&&src.granted(activity)&&MusicSessions.amazon(activity,src.active(activity))!=null;
                switch(HubBuilder.musicTile(chosen,amazonChosen,amazonSession)){
                    case CHOSEN_APP:{String why=Launch.open(activity,chosen,"Music");if(why!=null&&!why.isEmpty())info(why);return;}
                    case NOW_PLAYING:activity.startActivity(new Intent(activity,NowPlayingActivity.class));return;
                    default:activity.startActivity(new Intent(activity,MusicActivity.class));return;
                }}
            if ("xbox".equals(item.id) || "tvplus".equals(item.id)) { String no = Launch.kidsRefusal(activity, item.id, item.name); if (no != null) { info(no); return; } HouseholdActivity.action(activity, item.id); return; }
            // Live TV and every other app go through one gate (Launch.open): protection, not appearance (docs/VPN_PROTECTION.md).
            // Live TV with no app chosen or recognised: "Choose your Live TV app" and the picker (Launch.live), never a dead end.
            boolean live = "live".equals(item.id);
            String why = live && item.pkg == null ? Launch.live(activity) : Launch.open(activity, item.pkg, live ? "Live TV" : item.name);
            if (why != null && !why.isEmpty()) info(why);
        }

        /** The Live TV app was just chosen from a Live TV route: Live TV now, through the one gate. */
        void openLive() { home(); String why = Launch.live(activity); if (why != null && !why.isEmpty()) info(why); }
        private void info(String text) { info(text, 3500L); }
        /** A notice for {@code ms}; a longer one stays long enough to read. */
        private void info(String text, long ms) {
            message = text;
            messageUntil = SystemClock.uptimeMillis() + ms;
            invalidate();
            handler.postDelayed(this::invalidate, ms);
        }

        @Override protected void onDraw(Canvas c) {
            if(inputEvent>0){InputStats.add(SystemClock.uptimeMillis()-inputEvent);inputEvent=0;}
            super.onDraw(c);
            c.save();
            c.scale(getWidth() / (float) W, getHeight() / (float) H);
            long now = SystemClock.uptimeMillis();
            drawBackground(c, now);
            // Spec 4.8: a faint time-of-day wash over the light; the app's own colours stay the source.
            clockNow();
            if (!highContrast) {
                int wash = clockWash;   // the household's clock (HouseholdSettings), worked out once a minute
                if ((wash >>> 24) > 0) { paint.setShader(null); paint.setColor(wash); c.drawRect(0, 0, W, H, paint); }
            }
            // OLED care on the Sony: everything in front of the background orbits by two pixels every three minutes.
            boolean oled = oledRoom();
            if (oled) { int[] shift = DayMood.shift(System.currentTimeMillis()); c.translate(shift[0], shift[1]); }
            drawHeader(c);
            FixturePolicy.Card match = matchday();
            if (match != null) drawMatchday(c, match);
            float reveal = reveal(now);
            if (reveal > 0) {
                // The dock steps back and up, staying on the same plane, while the titles rise into view.
                int layer = c.saveLayerAlpha(0, 380, W, H, Math.round(255 - 150 * reveal));
                c.translate(0, -300 * reveal); c.scale(1 - .18f * reveal, 1 - .18f * reveal, 960, 876);
                drawDock(c, now, false); c.restoreToCount(layer);
                drawShelf(c, now, reveal);
            } else drawDock(c, now, true);
            drawTitle(c, now, reveal);
            if (menu) drawMenu(c);
            if (moving) drawHint(c, "Left / Right: move     OK: save     Back: cancel");

            if (messageUntil > now && !message.isEmpty()) hp.notice(c, message, glassKey(), glassOpaque());
            float dim = oledDim(now);
            if (dim > 0) { paint.setShader(null); paint.setColor(Color.argb(Math.round(255 * dim), 0, 0, 0)); c.drawRect(-4, -4, W + 4, H + 4, paint); }
            // Owner exception to SET-053: while an adult has alarms off on this TV, a small notice stays, drawn last so
            // nothing on Home covers it, and never focusable.
            if (alarmsOff) hp.alarmsOff(c);
            c.restore();
            if (dim > 0 && dim < .45f) postInvalidateDelayed(33);   // the 10-second fade
            boolean animating = (fadeAt != 0 && now - fadeAt < fadeMs()) || (titleAt > now - TITLE_MS) || (shelfAt != 0 && now - shelfAt < SHELF_MS);
            if (animating) postInvalidateDelayed(16);
            // The light drifts in the AmbientLayer, moved by the compositor; this view only redraws when something changes.
            if (fadeAt != 0 && now - fadeAt >= fadeMs()) { fadeAt = 0; formerScene = null; }
            if (shelfAt != 0 && now - shelfAt >= SHELF_MS) shelfAt = 0;
        }

        /**
         * The clock's text and the time-of-day wash, worked out once a minute (or when the household's zone or 12/24-hour
         * choice changes), never on every frame.
         */
        private String clockText = ""; private int clockWash; private long clockMinute = Long.MIN_VALUE;
        private java.time.ZoneId clockZone; private java.time.format.DateTimeFormatter clockShown;
        private void clockNow() {
            long minute = System.currentTimeMillis() / 60_000L;
            if (minute == clockMinute && zone == clockZone && clockFormat == clockShown) return;
            java.time.ZonedDateTime t = java.time.ZonedDateTime.now(zone);
            clockText = t.format(clockFormat); clockWash = DayMood.wash(t.getHour() * 60 + t.getMinute());
            clockMinute = minute; clockZone = zone; clockShown = clockFormat;
        }
        private static float ease(float t) { t = Math.max(0, Math.min(1, t)); return t * (2 - t); }
        /** 0 with the dock at rest, 1 with the titles fully raised. */
        private float reveal(long now) {
            if (shelfAt == 0 || calm()) return shelf ? 1 : 0;
            float t = ease((now - shelfAt) / (float) SHELF_MS);
            return shelf ? t : 1 - t;
        }

        /**
         * One crossfade at a time (spec 4.12): the outgoing scene, then the incoming one over it. Apps draw their live mesh
         * (a few moved radial shaders, nothing allocated per frame); titles draw one cached bitmap.
         */
        private void drawBackground(Canvas c, long now) {
            long fade = fadeMs();
            float t = fadeAt == 0 || fade == 0 ? 1 : Math.min(1, (now - fadeAt) / (float) fade);
            String former = formerScene == null ? "neutral" : formerScene;
            float e = t * t * (3 - 2 * t);   // ease in and out (spec 32.1)
            // App light lives in the AmbientLayer behind this view (unless Lightweight): here it is simply not drawn, so
            // a title's picture fades over it, or fades away from it, and app-to-app changes are the layer's alone.
            boolean layered = !light();
            if (layered && app(scene)) { if (t < 1 && !app(former)) drawScene(c, former, Math.round(255 * (1 - e)), 0, now); return; }
            if (t < 1 && !(layered && app(former))) drawScene(c, former, 255, 0, now);
            drawScene(c, scene, t < 1 ? Math.round(e * 255) : 255, t < 1 && !calm() && !light() && !app(scene) ? .02f * (1 - e) : 0, now);
        }

        private final RectF sceneRect = new RectF();
        /** An app's own branded atmosphere, a title's own poster expanded, or the neutral scene; never another item's image. */
        private void drawScene(Canvas c, String key, int alpha, float drift, long now) {
            Bitmap b = key.equals("neutral") ? null : key.startsWith("poster:") ? backdrops.get(key) : backdrops.app(lightKey(key));
            if (b == null) {
                drawNeutral(c, alpha, now);
                // Spec 4.6 source order, last step: the neutral scene, dimmed, while the title itself stays named on screen.
                if (key.startsWith("poster:")) { paint.setShader(null); paint.setColor(0x66060a12); paint.setAlpha(alpha * 0x66 / 255); c.drawRect(0, 0, W, H, paint); paint.setAlpha(255); }
                return;
            }
            sceneRect.set(-W * drift / 2, -H * drift / 2, W + W * drift / 2, H + H * drift / 2);
            paint.setShader(null); paint.setColor(Color.WHITE); paint.setAlpha(alpha);
            c.drawBitmap(b, null, sceneRect, paint); paint.setAlpha(255);
        }

        /** The focused item's name, faded in once its scene has settled; hidden while focus is still moving. */
        private void drawTitle(Canvas c, long now, float reveal) {
            if (titleHidden || sceneTitle.isEmpty() || menu || moving || header) return;
            // No label twice (DockLabels): on the dock, the name sits above it only when tiles show no label of their own.
            if (!shelf && (app(scene) || blank) && !DockLabels.titleAbove(labels())) return;
            int alpha = titleAt <= now - TITLE_MS ? 255 : titleAt > now ? 0 : Math.round(255 * (now - titleAt) / (float) TITLE_MS);
            if (alpha <= 0) { postInvalidateDelayed(16); return; }
            float y = 714 - 60 * reveal;
            hp.text(c, sceneTitle.length() > 60 ? sceneTitle.substring(0, 57) + "…" : sceneTitle, 960, y, 48, (alpha << 24) | (WHITE & 0xFFFFFF), false, Paint.Align.CENTER);
        }

        /** The coast picture's share of the neutral scene: 1 once it has faded in (at once with Reduce motion), 0 without it. */
        private float coastShown(long now) {
            if (coast == null) return 0;
            long fade = fadeMs();
            if (coastAt == 0 || fade == 0 || now - coastAt >= fade) { coastAt = 0; return 1; }
            float t = Math.max(0, (now - coastAt) / (float) fade); return t * t * (3 - 2 * t);
        }
        private void drawNeutral(Canvas c, int alpha, long now) {
            float shown = coastShown(now);
            if (shown >= 1) {
                paint.setShader(null); paint.setColor(Color.WHITE); paint.setAlpha(alpha);
                c.drawBitmap(coast, null, SCREEN, paint);
                paint.setAlpha(255);
                return;
            }
            drawFallback(c, alpha);
            if (coast == null) return;
            // The picture has just arrived: it fades in over the calm fallback.
            if (shown > 0) { paint.setShader(null); paint.setColor(Color.WHITE); paint.setAlpha(Math.round(alpha * shown)); c.drawBitmap(coast, null, SCREEN, paint); paint.setAlpha(255); }
            postInvalidateDelayed(16);
        }
        /** The calm fallback: the original illustrated gradient, drawn whenever the coast picture isn't there (yet). */
        private void drawFallback(Canvas c, int alpha) {
            gradient(c, 0xFF788DA7, 0xFFD4ACA1, 0xFF384C61, alpha);
            paint.setShader(null);
            paint.setColor(0x907991A5);
            c.drawRect(0, 475, W, H, paint);
            Path surf = this.surf;
            for (int j = 0; j < 6; j++) {
                surf.reset();
                int y = 530 + j * 95;
                surf.moveTo(0, y);
                for (int x = 0; x <= W; x += 40)
                    surf.lineTo(x, (float) (y + 13 * Math.sin(x / 160.0 + j)));
                paint.setColor(Color.argb(Math.min(170, alpha), 200, 220, 232));
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(3 + j);
                c.drawPath(surf, paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }

        private static final RectF SCREEN = new RectF(0, 0, W, H);
        private final Path surf = new Path();
        private void gradient(Canvas c, int top, int middle, int bottom, int alpha) {
            paint.setColor(Color.WHITE);
            paint.setShader(hp.neutralGradient(W, H, top, middle, bottom));
            paint.setAlpha(alpha);
            c.drawRect(0, 0, W, H, paint);
            paint.setAlpha(255); paint.setShader(null);
        }

        /** The clock (household zone, the TV's 12/24-hour choice) and the utility pill (UX-UTILITY-01): text-free glyphs. */
        private void drawHeader(Canvas c) {
            clockNow(); hp.text(c, clockText, 96, 142, 66, WHITE, false, Paint.Align.LEFT);
            String vpnLabel = pill.contains(HomeUtilities.VPN) ? VpnGate.label(activity) : "";   // keeps the VPN state fresh (sampled off the main thread)
            int n = pill.size(); if (n == 0) return;
            float right = 1817, left = right - (n * 96 + 32);
            glass(c, left, 62, right, 145, 30);
            for (int i = 0; i < n; i++) {
                float cx = left + 64 + i * 96, cy = 104; String id = pill.get(i);
                // One restrained lens on the focused icon, with a crisp outline (stronger with high contrast); never a pulse.
                if (header && i == headerIndex) hp.lens(c, cx, highContrast);
                switch (id) {
                    // Installed but not offering AirPlay: dimmed, and its focus label says why (UX-UTILITY-02).
                    case HomeUtilities.AIRPLAY: hp.airPlay(c, cx, cy, HomeUtilities.airPlayLook(AirPlayReceiver.ready, AirPlayReceiver.checking()), casting, AirPlayReceiver.ready); break;
                    // One rule for the pill (HomeUtilities.vpnLook): off is as dim as AirPlay off, with a slash; on is bright, ticked.
                    case HomeUtilities.VPN: hp.shield(c, cx, cy, HomeUtilities.vpnLook(VpnGate.current(), OwnVpn.phase())); hp.flag(c, cx + 21, cy + 15, shieldCountry()); break;
                    case HomeUtilities.VOICE: hp.microphone(c, cx, cy, prefs.getBoolean(Assistant.CONFIGURED, false)); break;
                    default: hp.gear(c, cx, cy); break;
                }
            }
            if (header && headerIndex >= 0 && headerIndex < n) {
                // The short label sits outside the icon, under the pill, only while it has focus.
                String words = HomeUtilities.label(pill.get(headerIndex), vpnLabel.isEmpty() ? vpnLabel : OwnVpn.shieldWords(), AirPlayReceiver.ready, AirPlayReceiver.checking());
                if (HomeUtilities.VOICE.equals(pill.get(headerIndex))) words = HomeUtilities.voiceLabel(prefs.getBoolean(Assistant.CONFIGURED, false));
                String country = NordCountry.shown(NordCountry.code, VpnGate.current());
                // Unified TV's own VPN names its country itself (OwnVpn.shieldWords); NordVPN's app's comes from its notice.
                if (HomeUtilities.VPN.equals(pill.get(headerIndex)) && country != null && OwnVpn.phase() == OwnVpn.Phase.OFF) words += " · " + NordCountry.name(country);
                float cx = Math.min(left + 64 + headerIndex * 96, W - 80 - 6.5f * words.length());
                hp.text(c, words, cx, 186, 23, WHITE, false, Paint.Align.CENTER);
            }
        }
        /**
         * Spec 7: a small glass card under the clock: the team's generated badge (its short name on its two colours; never a
         * crest), the match, then "Kick-off 19:45", "Kick-off moved to 19:45", "Moved to Sunday 3 November" or a red-dot
         * "Live". Never a score.
         */
        private void drawMatchday(Canvas c, FixturePolicy.Card m) {
            type.setTextSize(28); type.setTypeface(HomePaint.MEDIUM);
            boolean badge = m.team != null && !m.team.shortName.isEmpty();
            float x = badge ? 186 : 116, w = Math.max(300, Math.min(780, type.measureText(m.match) + (x - 84) + 32));
            glass(c, 84, 178, 84 + w, 288, 24);
            if (badge) hp.badge(c, m.team, 140, 233);
            hp.text(c, m.match, x, 224, 28, WHITE, true, Paint.Align.LEFT);
            if (m.live) { paint.setShader(null); paint.setColor(0xFFE5484D); c.drawCircle(x + 8, 257, 7, paint); hp.text(c, "Live", x + 24, 266, 24, WHITE, false, Paint.Align.LEFT); }
            else hp.text(c, m.when, x, 266, 24, MUTED, false, Paint.Align.LEFT);
        }
        /**
         * Owner design: while an iPhone is casting, the glyph brightens to full white with a soft halo. Known only when
         * AirPin reports a playing media session and the owner has allowed notification access; otherwise it stays at 70 %.
         */
        private volatile boolean casting;
        private void casting() {
            if (!AirPlayReceiver.ready) { if (casting) { casting = false; postInvalidate(); } return; }
            // Each minute: AirPin's package from the last scan (utilities), never a fresh walk of every launchable app.
            String pkg = airPin;
            if (pkg == null) { if (casting) { casting = false; postInvalidate(); } return; }
            Thread t = new Thread(() -> {
                boolean now = MediaWatch.sessionPlayingFor(activity, pkg);
                if (now != casting) { casting = now; postInvalidate(); }
            }, "airplay-casting");
            t.setDaemon(true); t.start();
        }

        /**
         * UX-DOCK-08/09: one centred glass dock with the profile's 6 or 8 places (DockCapacity); eight scale the six-place
         * tile and spacing, so both fit the safe area with no scrolling or clipping. Empty places are faint wells that focus
         * never lands on; the household's tiles fill them from the left.
         */
        private void drawDock(Canvas c, long now, boolean resting) {
            final int count = dock.size();
            if (count == 0) {
                glass(c, 230, 795, 1690, 1000, 36);
                hp.text(c, "No apps on Home yet. Add them in Settings > Apps & Shortcuts.", 960, 900, 38, WHITE, false, Paint.Align.CENTER);
                return;
            }
            final int places = capacity;   // loadDock keeps the list within it
            // Run 106 (owner's Sony): the places are laid out from the view's real size and the part of it on the screen
            // (DockCapacity.fit), so the dock always fits with its side margins; on a 16:9 view this is the approved geometry.
            final DockCapacity.Fit fit = dockFit(places);
            final float s = fit.ky, cell = fit.tileW, cy = 858;
            float full = fit.width, left = fit.left;
            glass(c, left, cy - 111 * s, left + full, 1005, 37);
            String mode = labels(); int labelSize = Math.round(DockCapacity.labelSize(places) * textScale);   // SET-073 Text size
            int labelled = header || shelf ? -1 : focusedPlace();   // the place whose label shows (Focused only)
            for (int i = 0; i < places; i++) {
                float x = fit.slot(i), mid = x + cell / 2;
                float tileTop = cy - 80 * s, tileBottom = cy + 81 * s, r = 27 * s;
                if (i == count && blank && !header) {   // the first empty place, focused: "+", "Add an app" (OK chooses one)
                    hp.card(c, x, tileTop, x + cell, tileBottom, r, 0x40FFFFFF, 0x1FFFFFFF);
                    c.save(); c.scale(fit.kx, s, mid, cy); DockGlyphs.draw(c, DockLabels.ADD, mid, cy, icon, glyph, rect, null); c.restore();
                    boolean strong = highContrast;
                    outline.setColor(strong ? 0xFFFFFFFF : 0xD9F4F1F2); outline.setStrokeWidth(strong ? 4 : 3);
                    c.drawRoundRect(x - 5 * s, tileTop - 5 * s, x + cell + 5 * s, tileBottom + 5 * s, 31 * s, 31 * s, outline); outline.setStrokeWidth(2);
                    if (DockLabels.shows(mode, i, labelled)) {
                        type.setTextSize(labelSize); type.setTypeface(HomePaint.REGULAR);
                        hp.text(c, DockLabels.fit(DockLabels.ADD_LABEL, fit.label(true), measure), mid, 982, labelSize, WHITE, false, Paint.Align.CENTER);
                    }
                    continue;
                }
                if (i >= count) {   // an empty place: a faint well; only the first one takes focus (above), never filled for the household
                    rect.set(x, tileTop, x + cell, tileBottom); paint.setShader(null); paint.setColor(0x12FFFFFF); c.drawRoundRect(rect, r, r, paint);
                    outline.setColor(0x26FFFFFF); outline.setStrokeWidth(1.5f); c.drawRoundRect(rect, r, r, outline); outline.setStrokeWidth(2);
                    continue;
                }
                boolean selected = i == index && !blank && !header;   // one focus at a time: in the top row the tile rests
                float scale = selected ? 1.07f : 1;
                if (selected && focusAt > 0 && !reduceMotion && !lightweight) {
                    float t = shelf ? 1 : Math.min(1, (now - focusAt) / (float) TILE_MS);
                    scale = 1 + .07f * (t * (2 - t));
                    if (t < 1) postInvalidateDelayed(16);
                }
                Item item = dock.get(i);
                c.save();
                c.scale(scale, scale, mid, cy);
                // A soft halo in the app's own colour behind the lifted tile (spec 32.3); its gradients are kept (HomePaint).
                if(selected)hp.halo(c,mid,cy,s,glow(item));
                // UX-ICON-01..03: one neutral glass tile for every app, a simple white glyph on it; never text or a full-colour icon.
                hp.card(c, x, tileTop, x + cell, tileBottom, r, 0x40FFFFFF, 0x1FFFFFFF);
                if(selected)glass(c, x,tileTop,x+cell,tileBottom,r);
                c.save(); c.scale(fit.kx, s, mid, cy); tileGlyph(c, item, mid, cy); c.restore();
                if (selected) {
                    // A crisp, luminous outline on the focused tile, brighter still with high contrast.
                    boolean strong = highContrast;
                    outline.setColor(strong ? 0xFFFFFFFF : 0xD9F4F1F2); outline.setStrokeWidth(strong ? 4 : 3);
                    c.drawRoundRect(x - 5 * s, tileTop - 5 * s, x + cell + 5 * s, tileBottom + 5 * s, 31 * s, 31 * s, outline);
                    outline.setStrokeWidth(2);
                }
                c.restore();
                // UX-ICON-05: labels outside the tiles, as the profile chose (Focused only by default); the tiles never move.
                // Long names end in an ellipsis within their own place (Always show) or two places (the one focused label).
                if (DockLabels.shows(mode, i, labelled)) {
                    type.setTextSize(labelSize); type.setTypeface(HomePaint.REGULAR);
                    hp.text(c, DockLabels.fit(item.name, fit.label(!DockLabels.ALWAYS.equals(mode)), measure), mid, 982, labelSize, WHITE, false, Paint.Align.CENTER);
                }
            }
            if (!resting) return;
            outline.setColor(0x9acbd8e7);outline.setStrokeWidth(2);c.drawPath(down,outline);
        }
        /** The small "Down: films and TV" chevron under the resting dock: always the same, so made once. */
        private final Path down = new Path();
        { down.moveTo(947,1035); down.lineTo(960,1046); down.lineTo(973,1035); }
        /** The focused tile's halo colour (its light's accent, no alpha): worked out when focus or the light changes. */
        private String glowFor; private int glowGen = -1, glowNow;
        private int glow(Item item) {
            if (!item.id.equals(glowFor) || glowGen != snapGen) { glowFor = item.id; glowGen = snapGen; glowNow = AmbientMesh.accent(lightKey(item.id)) & 0x00FFFFFF; }
            return glowNow;
        }

        /** Measures a label in the current type, for DockLabels.fit (made once, not per frame). */
        private final java.util.function.ToDoubleFunction<String> measure = t -> type.measureText(t);

        /** The tile's glyph (DockLabels.glyph, drawn by DockGlyphs): original, simple vector symbols; no brand artwork is copied. */
        private void tileGlyph(Canvas c, Item item, float cx, float cy) {
            String g = glyphOf(item);
            // No mark of its own: its banner, else its (sharp) icon filling the tile, else its name (DockGlyphs.app).
            if ("mono".equals(g)) DockGlyphs.app(c, cx, cy, item.banner, item.crisp != null ? item.crisp : item.icon, item.name, icon, glyph, rect);
            else DockGlyphs.draw(c, g, cx, cy, icon, glyph, rect, item.icon);
        }

        private final Path cardClip = new Path(); private final RectF posterRect = new RectF();
        /** One row of the household's own titles. The focused poster lifts; the rest recede but never vanish (spec 4.6). */
        private void drawShelf(Canvas c, long now, float reveal) {
            int entries = posters.size() + 1;
            float w = 186, h = 279, gap = 30, top = 735 + (1 - reveal) * 380;
            int focus = Math.min(posterIndex, entries - 1);
            for (int i = 0; i < entries; i++) {
                float x = 960 - w / 2 + (i - focus) * (w + gap);
                if (x + w < -40 || x > W + 40) continue;
                boolean selected = shelf && i == focus;
                float scale = 1;
                if (selected) {
                    float t = calm() ? 1 : Math.min(1, (now - focusAt) / (float) TILE_MS);
                    scale = 1 + .08f * ease(t);
                    if (t < 1) postInvalidateDelayed(16);
                }
                c.save(); c.scale(scale, scale, x + w / 2, top + h);
                if (selected) {
                    c.save(); c.translate(x + w / 2, top + h + 8); c.scale(1, .22f);
                    paint.setShader(hp.posterShadow());
                    c.drawCircle(0, 0, 150, paint); c.restore(); paint.setShader(null); c.translate(0, -14);
                }
                if (i < posters.size()) poster(c, posters.get(i), x, top, w, h);
                else {
                    glass(c, x, top, x + w, top + h, 22);
                    hp.text(c, !libraryKnown ? "Films & TV" : libraryReady ? "View All" : Profiles.kids(prefs) ? "Ask an adult" : "Set up", x + w / 2, top + h / 2 - 6, 30, WHITE, true, Paint.Align.CENTER);
                    hp.text(c, "Films & TV", x + w / 2, top + h / 2 + 32, 24, MUTED, false, Paint.Align.CENTER);
                }
                if (!selected && shelf) { paint.setShader(null); paint.setColor(0x52000000); rect.set(x, top, x + w, top + h); c.drawRoundRect(rect, 22, 22, paint); }
                if (selected && highContrast) { outline.setColor(0xCCFFFFFF); outline.setStrokeWidth(3); c.drawRoundRect(x - 3, top - 3, x + w + 3, top + h + 3, 24, 24, outline); }
                c.restore();
            }
            if (!shelfLine.isEmpty()) {
                // The job's progress, or why there are no posters; on the no-key line, Up then OK opens that setting.
                if (shelfHint) { type.setTextSize(26); float half = type.measureText(shelfLine) / 2 + 28; glass(c, 960 - half, top - 82, 960 + half, top - 26, 28);
                    outline.setColor(0xCCFFFFFF); outline.setStrokeWidth(3); c.drawRoundRect(960 - half, top - 82, 960 + half, top - 26, 28, 28, outline); }
                hp.text(c, shelfLine, 960, top - 45, 26, shelfHint ? WHITE : MUTED, shelfHint, Paint.Align.CENTER);
            }
            else if (posters.isEmpty() && postersLoading) hp.text(c, "Finding your films and TV…", 960, top - 40, 26, MUTED, false, Paint.Align.CENTER);
            // NAV-05: an unreachable or empty library is a friendly state, never an address prompt; OK on the card reconnects.
            else if (posters.isEmpty() && libraryReady && postersAt > 0) hp.text(c, Profiles.kids(prefs) ? "Nothing in the Kids folders yet. Ask an adult to add some." : HomeShelf.unanswered(), 960, top - 40, 26, MUTED, false, Paint.Align.CENTER);
        }

        /** A title's own server artwork, or a plain titled card: never another title's picture. */
        private void poster(Canvas c, HomeShelf.Poster p, float x, float top, float w, float h) {
            Bitmap art = posterArt.get(p.id);
            rect.set(x, top, x + w, top + h);
            if (art == null) {
                // A dark glass card with the title laid out inside it (TileText: two lines at most, then an ellipsis) and
                // its year on a small line of its own; never a flat grey box, never text outside the card.
                glass(c, x, top, x + w, top + h, 22);
                paint.setShader(null); paint.setColor(0x73060A12); c.drawRoundRect(rect, 22, 22, paint);
                TileLayout t = tileLayout(p, w); List<String> lines = t.lines; float size = t.size;
                float lh = size * 1.2f, block = lh * lines.size() + (p.year.isEmpty() ? 0 : 30), y = top + h / 2 - block / 2 + size;
                for (int i = 0; i < lines.size(); i++) hp.text(c, lines.get(i), x + w / 2, y + lh * i, Math.round(size), WHITE, true, Paint.Align.CENTER);
                if (!p.year.isEmpty()) hp.text(c, p.year, x + w / 2, y + lh * lines.size() + 4, 20, MUTED, false, Paint.Align.CENTER);
                return;
            }
            cardClip.reset(); cardClip.addRoundRect(rect, 22, 22, Path.Direction.CW);
            c.save(); c.clipPath(cardClip);
            float scale = Math.max(w / art.getWidth(), h / art.getHeight()), aw = art.getWidth() * scale, ah = art.getHeight() * scale;
            paint.setShader(null); paint.setColor(Color.WHITE);
            posterRect.set(x + (w - aw) / 2, top + (h - ah) / 2, x + (w + aw) / 2, top + (h + ah) / 2);
            c.drawBitmap(art, null, posterRect, paint);
            c.restore();
        }

        /** A title laid out on a Home tile: its lines and the size they are drawn at. */
        static final class TileLayout { final List<String> lines; final float size; TileLayout(List<String> lines, float size) { this.lines = lines; this.size = size; } }
        /**
         * Rule 5 (review, 27 October 2026): a title is measured once per poster and tile width, not on every frame. The
         * layouts are dropped when the row reloads, and when Home is hidden.
         */
        private final java.util.Map<String, TileLayout> tileLayouts = new java.util.HashMap<>();
        /** For tests: how many titles have been measured (a seam: a second frame must not add to it). */
        int tileMeasures;
        TileLayout tileLayout(HomeShelf.Poster p, float w) {
            String k = p.id + "|" + w; TileLayout t = tileLayouts.get(k); if (t != null) return t;
            tileMeasures++;
            float inner = w - 32; float textSize = type.getTextSize(); Typeface face = type.getTypeface();
            type.setTypeface(HomePaint.MEDIUM);
            float size = TileText.size(p.title, inner, 26, 18, (at, x) -> { type.setTextSize(at); return (double) type.measureText(x); });
            type.setTextSize(size);
            t = new TileLayout(TileText.lines(p.title, inner, TileText.LINES, x -> type.measureText(x)), size);
            type.setTextSize(textSize); type.setTypeface(face);
            tileLayouts.put(k, t); return t;
        }
        /** NAV-03: the first meaningful title (Continue Watching when there is one, by default), else the Library card. */
        private boolean shelfMoved;
        private int landingPoster() {
            long[] resume = new long[posters.size()]; for (int i = 0; i < resume.length; i++) resume[i] = posters.get(i).resume;
            return HomeUtilities.libraryLanding(resume, prefs.getString(HomeUtilities.LANDING, "continue"));
        }
        private void openShelf() {
            if (menu || moving) return;
            shelf = true; shelfAt = calm() ? 0 : SystemClock.uptimeMillis(); shelfMoved = false;
            // Whether a library is set up comes from the encrypted store, so it is worked out with the row on the worker
            // (loadPosters), never on the main thread (owner's Sony, build run 106). Its last answer is kept in a plain
            // preference and used at once; never known yet, the end card has a neutral label until the worker answers.
            Boolean known = HomeShelf.known(prefs); if (known != null) { libraryReady = known; libraryKnown = true; }
            posterIndex = landingPoster(); shelfHint = false;
            moved(); loadPosters(false); invalidate();
        }
        private void closeShelf() {
            shelf = false; shelfHint = false; shelfAt = calm() ? 0 : SystemClock.uptimeMillis(); handler.removeCallbacks(backdropLater);
            moved(); invalidate();
        }
        /**
         * The newest list's first titles (the saved one, or what the background job has found so far), then each title's own
         * poster: TMDB's when the household has added its key, the media server's own picture (albumArtURI) until then, else
         * a glass title card. Backgrounds are asked for on focus (askBackdrop). Memory stays bounded: 18 posters at most.
         * {@code force}: again now (the job found more titles, or finished).
         */
        private void loadPosters(boolean force) {
            long now = SystemClock.uptimeMillis();
            if (postersLoading || (!force && !posters.isEmpty() && now - postersAt < 10 * 60_000L && libraryKnown)) return;
            postersLoading = true; shelfReloadAt = now; invalidate();
            boolean kids = Profiles.kids(prefs);
            try { shelfWorker.execute(() -> {
                List<HomeShelf.Poster> found;
                try { found = HomeShelf.load(activity); } catch (Exception e) { found = new ArrayList<>(); }
                // The key and the server's id come from the encrypted store: read here, never on the main thread.
                boolean on = Posters.get(activity).usable(); String udn = LibraryFolders.library(activity).udn(); boolean configured = HomeShelf.configured(activity);
                final List<HomeShelf.Poster> ready = found;
                handler.post(() -> { libraryReady = configured; libraryKnown = true; HomeShelf.Poster focused = posterIndex < posters.size() ? posters.get(posterIndex) : null; boolean onLibraryCard = !posters.isEmpty() && posterIndex >= posters.size();
                    posters = ready; tileLayouts.clear(); postersLoading = false; postersAt = SystemClock.uptimeMillis(); postersOn = on; shelfUdn = udn;
                    shelfLine = HomeShelf.line(LibraryCollector.get(activity).status(), kids, !ready.isEmpty(), on); if (!keyLineShown()) shelfHint = false;
                    posterIndex = keptFocus(focused, onLibraryCard); if (shelf) { handler.removeCallbacks(commitFocus); handler.post(commitFocus); } invalidate();
                    // Each title's own poster, asked in row order and delivered on the main thread (Posters' cache).
                    Posters art = Posters.get(activity);
                    for (HomeShelf.Poster p : ready) {
                        if (p.card == null || posterArt.containsKey(p.id)) continue;
                        art.poster(p.card, udn, false, b -> { if (b != null) { posterArt.put(p.id, b); invalidate(); } });
                    }
                });
            }); } catch (java.util.concurrent.RejectedExecutionException e) { postersLoading = false; }
        }
        /**
         * Where focus goes when the row reloads (review: titles found in the background were inserted ahead of it, so the
         * focused title and its background changed under the household): the same title, by its id, wherever it now is;
         * the Library card if that had focus; otherwise the landing title, or the nearest place.
         */
        private int keptFocus(HomeShelf.Poster focused, boolean onLibraryCard) {
            if (focused != null) for (int i = 0; i < posters.size(); i++) if (posters.get(i).id.equals(focused.id)) return i;
            if (onLibraryCard && shelfMoved) return posters.size();
            return shelf && !shelfMoved ? landingPoster() : Math.min(posterIndex, posters.size());
        }
        /** Whether the row's line is the no-key one (Adults with titles and no TMDB key), which Up reaches and OK opens. */
        private boolean keyLineShown() { return Posters.ROW_HINT.equals(shelfLine); }
        /** Settings > Library & Media > Film posters: the phone setup step for the key (Settings asks for the adult PIN). */
        private void openKeySetting() {
            try { activity.startActivity(new Intent(activity, SettingsActivity.class).putExtra("category", SettingsActivity.LIBRARY).putExtra("task", SettingsActivity.PHONE_TMDB)); }
            catch (RuntimeException e) { info("Unable to open Settings"); }
        }
        /**
         * The background job moved on (at most twice a second): the row's line at once; the titles found so far again while
         * the row is open (every couple of seconds while it isn't full, then rarely), and once more when the job is done,
         * so new posters show. A closed row just reloads the next time it opens.
         */
        private void libraryJobChanged() {
            LibraryCollector.Status s = LibraryCollector.get(activity).status();
            String line = HomeShelf.line(s, Profiles.kids(prefs), !posters.isEmpty(), postersOn);
            if (!line.equals(shelfLine)) { shelfLine = line; if (!keyLineShown()) shelfHint = false; invalidate(); }
            boolean ended = !s.busy() && s.pass != shelfPass && s.phase != LibraryCollector.Phase.IDLE;
            if (ended) shelfPass = s.pass;
            if (!shelf) { if (s.busy() || ended) postersAt = 0; return; }
            long now = SystemClock.uptimeMillis(), gap = s.scanning() ? (posters.size() < HomeShelf.MAX ? 2000 : 15_000) : 10_000;
            boolean due = (s.scanning() && s.found != shelfFound) || s.phase == LibraryCollector.Phase.POSTERS;
            handler.removeCallbacks(libraryJob);
            if (ended || (due && now - shelfReloadAt >= gap)) { shelfFound = s.found; loadPosters(true); }
            else if (due) handler.postDelayed(libraryJob, gap - (now - shelfReloadAt));   // looked again once the gap is over
        }
        /**
         * The focused title's own background (owner, build run 99): its TMDB backdrop, or its poster softened; never another
         * title's picture (rule 4). At once when it is in memory; otherwise asked for once focus has settled (SPEC 7.4,
         * 135 ms), only the newest kept (Posters.latestBackdrop), decoded at the backdrop size (RGB_565 on a 2 GB TV).
         */
        private void askBackdrop(HomeShelf.Poster p) {
            handler.removeCallbacks(backdropLater); backdropFor = null;
            if (p.card == null || backdrops.get("poster:" + p.id) != null) return;
            Bitmap ready = Posters.get(activity).cachedBackdrop(p.card, lightBackdrop());
            if (ready != null) { backdrops.put("poster:" + p.id, ready); invalidate(); return; }
            backdropFor = p; handler.postDelayed(backdropLater, DlnaLibraryActivity.BACKDROP_SETTLE_MS);
        }
        private void askBackdropNow() {
            HomeShelf.Poster p = backdropFor; backdropFor = null;
            if (p == null || !shelf || !scene.equals("poster:" + p.id)) return;
            Posters.get(activity).latestBackdrop(p.card, shelfUdn, lightBackdrop(), b -> { if (b == null) return; backdrops.put("poster:" + p.id, b);
                // A title already in focus gets its own backdrop with a dissolve, not a pop.
                if (scene.equals("poster:" + p.id)) { formerScene = "neutral"; fadeAt = fadeMs() == 0 ? 0 : SystemClock.uptimeMillis(); } invalidate(); });
        }
        /** As the library: Lightweight rendering or a low-RAM TV takes the softened poster (one small picture). */
        private Boolean lowRam;
        private boolean lightBackdrop() {
            if (lowRam == null) { android.app.ActivityManager am = (android.app.ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE); lowRam = am != null && am.isLowRamDevice(); }
            return light() || lowRam;
        }
        /** OK on a title plays it or opens its collection; the last card opens the full library or setup. A fade, never a flash. */
        private void openEntry() {
            Intent next;
            if (posterIndex < posters.size()) {
                HomeShelf.Poster p = posters.get(posterIndex);
                LibraryCatalogue.Title t = p.card == null ? null : p.card.title;
                if (t != null && !t.url.isEmpty()) next = PlaybackPrefs.player(activity, t);
                else if (p.card != null && p.card.show != null) next = new Intent(activity, DlnaLibraryActivity.class).putExtra("show", p.card.show.key);
                else next = new Intent(activity, LibraryActivity.class);
            } else { Launch.library(activity); return; }
            try { activity.startActivity(next); activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out); }
            catch (RuntimeException e) { info("Unable to open Films & TV"); }
        }

        private static final String[] MENU = {"Move", "Replace with another app", "Remove from Home", "App information", "Cancel"},
                MUSIC_MENU = {"Open Amazon Music app", "Move", "Replace with another app", "Remove from Home", "App information", "Cancel"};
        /** The hold menu as it opened: the Music tile adds the Amazon Music app first when it is installed (OD-27). */
        private String[] menuNow = MENU;
        private String[] menuFor(Item item) { return "music".equals(item.id) && AmazonMusic.installed(activity) != null ? MUSIC_MENU : MENU; }
        private void drawMenu(Canvas c) {
            paint.setShader(null); paint.setColor(0x92000000); c.drawRect(0, 0, W, H, paint);
            glass(c, 625, 330, 1295, 790, 35);
            hp.text(c, index >= 0 && index < dock.size() ? dock.get(index).name : "Edit Home", 960, 415, 48, WHITE, false, Paint.Align.CENTER);
            String[] actions = menuNow;
            for (int j = 0; j < actions.length; j++) {
                if (j == menuIndex) glass(c, 695, 497 + 58 * j, 1225, 550 + 58 * j, 17);
                hp.text(c, actions[j], 960, 534 + 58 * j, 31, WHITE, false, Paint.Align.CENTER);
            }
        }

        private void drawHint(Canvas c, String s) {
            hp.text(c, s, 960, 1057, 21, 0xEEFFFFFF, false, Paint.Align.CENTER);
        }



        /** Glass lit by the scene in focus (a title's scene: the neutral one), solid with Reduce transparency or high contrast. */
        private void glass(Canvas c, float l, float t, float r, float b, float radius) { hp.glass(c, l, t, r, b, radius, glassKey(), glassOpaque()); }
        private boolean glassOpaque() { return opaque || highContrast; }
        /** The glass's scene, worked out when the scene or the light changes, not for every pane of every frame. */
        private String glassScene, glassKeyNow = "neutral"; private int glassGen = -1;
        private String glassKey() {
            if (glassScene != scene || glassGen != snapGen) { glassScene = scene; glassGen = snapGen; glassKeyNow = scene.startsWith("poster:") ? "neutral" : lightKey(scene); }
            return glassKeyNow;
        }
    }
}
