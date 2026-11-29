package io.unifiedtv.preview;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;

/**
 * "Doorbell, alarms & this TV": what Home Assistant shows on this TV, inside the Settings glass sheet. Rebuilt for the
 * owner on the Sony (run 106, 3 November 2026: "why none chosen? do I need to do anything when someone presses my Ring
 * doorbell?"): a status card that says in plain words what happens now, the doorbell's three rows with a line each, a test
 * that shows the real card, Xbox and the alarms. Each choice opens a list inside the same sheet (one panel at a time, OD-19):
 * plain labels, Ring's own first, the current choice ticked, None, and "Show everything" for the rest. One clear doorbell is
 * chosen automatically. The Frame's items never appear here: the Frame runs the separate Samsung app.
 */
final class HouseholdPage {
    /** Record key, the row's words, and the list's title. Xbox only on the Sony (DockPolicy). */
    static final String[][] ITEMS = {
        {"door", "Doorbell press", "Doorbell press"}, {"motion", "Motion at the door (optional)", "Motion at the door"},
        {"person", "Person at the door", "Person at the door"},
        {"camera", "Picture", "Picture when it rings"}, {"calendar", "Football fixtures calendar", "Football fixtures calendar"},
        {"xbox", "Turn on the Xbox from this TV", "Turn on the Xbox"}};
    /** The Frame's items, kept in old records but never offered on Android. */
    static final Set<String> FRAME_ONLY = new HashSet<>(Arrays.asList("tvplus", "art", "ringEnter", "ringExit"));
    /** The rows' words when nothing is chosen (owner: never "none chosen"). */
    static final String NOT_SET = "Not set up — choose", OFF = "Off", XBOX_NOT_SET = "Not set up — choose a Home Assistant script", TICK = "  ✓";
    static final String NO_RING = "No Ring doorbell found in Home Assistant. Add the Ring integration in Home Assistant (Settings > Devices & services > Add integration > Ring), then come back.";
    /** One line under each row. */
    static final String DOOR_LINE = "When someone presses the doorbell, the TV shows who's there.",
        PERSON_LINE = "A small notice when someone moves at the door. Off unless you choose it.",
        PERSON_ONLY_LINE = "A small notice only when the doorbell is sure it saw a person.",
        CAMERA_LINE = "The picture shown when the doorbell rings.",
        TEST_LINE = "Shows exactly what appears when someone rings, marked TEST. Back closes it.",
        XBOX_LINE = "Pick the Home Assistant script or scene that turns your Xbox on. Unified TV runs it when you choose Xbox.",
        ALARM_LINE = "Alarms show over everything, even the doorbell. Your detectors work as normal.",
        ROOM_LINE = "How Home Assistant knows this TV, for showing alerts here.";
    static final String ROOM = "room";

    /** A row's value before the household record has been read (a moment, on the worker): never "Not set up" by guess. */
    static final String CHECKING = "checking…";
    private final SettingsActivity a;
    /** Home Assistant itself (the network): slow, so never in front of a save. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /**
     * The household record (encrypted): read and saved here, never on the main thread (2 GB TVs; owner's Sony, build run
     * 106). One at a time, so a save always starts from the record as saved; a save under way finishes even as Settings
     * closes.
     */
    private final Lanes.Lane saves = Lanes.serial("household-record");
    private HaEntities.Snapshot snapshot;
    private boolean loading;
    /**
     * The record as last read or saved, in memory for this Settings visit only (never written in plain): the page draws
     * from it at once, and it is read again on the worker each time the page is entered. Null until first read.
     */
    private JSONObject config;
    private boolean configStale = true, configReading;
    /** Home Assistant set up, as the worker last found it (null: not yet; the remembered answer is used meanwhile). */
    private Boolean haSaved;
    /** The list open inside the sheet (a record key, or ROOM), and whether it shows everything. */
    private String picking; private boolean everything;

    HouseholdPage(SettingsActivity activity) { a = activity; }
    void close() { worker.shutdownNow(); saves.closeWhenDone(); }
    /** Leaving the page: the next visit reads Home Assistant and the record again (drawing first from what it had). */
    void reset() { snapshot = null; picking = null; everything = false; configStale = true; haSaved = null; }
    /** Tests: what Home Assistant would answer, without a network. */
    static volatile HaEntities.Snapshot snapshotForTests;
    /** Which list is open inside the sheet; null on the page itself. */
    String picking() { return picking; }

    /** What the page draws from: the record as last read (an empty one until then; {@link #known} says which). */
    private JSONObject config() { return config == null ? new JSONObject() : config; }
    private boolean known() { return config != null; }
    /** The encrypted record itself, for drawing: on the worker only. An empty record when there is none or it can't be read. */
    static JSONObject read(android.content.Context c) { try { return saved(c); } catch (Exception e) { return new JSONObject(); } }
    /**
     * The record before a change: on the worker only. An empty record only when there is none; one that can't be read
     * (the Keystore turned it down, storage failed) throws, so a change is never saved over a record it couldn't read.
     */
    static JSONObject saved(android.content.Context c) throws Exception { return new Vault(c).read("household"); }
    /** Reads the record on the worker; the page is drawn again in place only if it says something new. */
    private void readConfig() {
        if (configReading) return; configReading = true; android.content.Context app = a.getApplicationContext();
        saves.execute(() -> { JSONObject next = read(app);
            a.runOnUiThread(() -> { configReading = false; if (a.isDestroyed()) return;
                boolean changed = config == null || !config.toString().equals(next.toString()); config = next; configStale = false;
                if (changed && a.on(-1, SettingsActivity.HOUSEHOLD)) LibraryPage.keepFocus(a, a::refresh); }); });
    }
    /** A change to the record, made on the worker: read afresh, changed, saved. */
    interface Change { void apply(JSONObject config) throws Exception; }
    /** What follows a save, on the worker right after it: a plain mirror others read (Home's alarm notice, Smart Home's row). */
    interface Saved { void apply(android.content.Context app); }
    private void change(Change change, Runnable done) { change(change, null, done); }
    /**
     * Saves off the main thread with the same words as before: on success {@code after} runs on the worker at once (so it
     * happens even when Settings has closed), the page's copy becomes the saved record and {@code done} runs on the main
     * thread; on failure, a record that couldn't be read included, "Couldn't save on this TV. Nothing was changed." and
     * nothing else: nothing is saved over it.
     */
    private void change(Change change, Saved after, Runnable done) {
        android.content.Context app = a.getApplicationContext();
        saves.execute(() -> { JSONObject next = null; boolean ok;
            try { next = saved(app); change.apply(next); new Vault(app).save("household", next); ok = true; } catch (Exception e) { ok = false; }
            if (ok && after != null) try { after.apply(app); } catch (RuntimeException ignored) { /* the record is saved; the mirror is made again later */ }
            boolean saved = ok; JSONObject made = next;
            a.runOnUiThread(() -> { if (a.isDestroyed()) return;
                if (!saved) { a.note(SetupPages.SAVE_FAILED); return; }
                config = made; configStale = false; if (done != null) done.run(); }); });
    }
    /** This TV: the saved TCL or Sony choice, else by maker. A Frame saved by an older version counts as unset. */
    static String room(String saved, String manufacturer) {
        for (String[] r : HaEntities.ANDROID_ROOMS) if (r[0].equals(saved)) return saved;
        return manufacturer != null && manufacturer.toLowerCase(Locale.ROOT).contains("sony") ? "sony" : "tcl";
    }
    private String room() { return room(a.getSharedPreferences(HouseholdSettings.PREFS, 0).getString("room", ""), Build.MANUFACTURER); }
    /** Which items this TV shows. */
    static boolean visible(String key, String room) {
        if (FRAME_ONLY.contains(key)) return false;
        return !key.equals("xbox") || room.equals("sony");
    }

    /**
     * Home Assistant on the worker: whether it is set up (remembered as a plain answer), what it knows, and the one clear
     * doorbell chosen by itself and saved (on the record's own worker, before the page is drawn again with all of it).
     */
    private void refresh() {
        if (loading) return; loading = true;
        android.content.Context app = a.getApplicationContext(); String room = room();
        worker.execute(() -> {
            boolean saved = HubBuilder.homeAssistant(app);
            HaEntities.Snapshot next = snapshotForTests;
            if (next == null) { JSONObject ha; try { ha = new Vault(app).read("ha"); } catch (Exception e) { ha = new JSONObject(); } next = HaEntities.fetch(ha); }
            HaEntities.Snapshot done = next; JSONObject[] record = {null}; boolean[] failed = {false};
            try { saves.submit(() -> { JSONObject was, now;
                // A record that can't be read is never saved over: what would be chosen by itself is said to have failed.
                try { was = saved(app); } catch (Exception e) { failed[0] = autoSelect(new JSONObject(), done, room); return; }
                try { now = new JSONObject(was.toString()); } catch (Exception e) { now = was; }
                if (autoSelect(now, done, room)) { try { new Vault(app).save("household", now); record[0] = now; } catch (Exception e) { record[0] = was; failed[0] = true; } }
                else record[0] = was; }).get(); }
            catch (Exception e) { if (e instanceof InterruptedException) Thread.currentThread().interrupt(); }
            a.runOnUiThread(() -> { loading = false; if (a.isDestroyed()) return; snapshot = done; haSaved = saved;
                if (record[0] != null) { config = record[0]; configStale = false; }
                if (failed[0]) a.note(SetupPages.SAVE_FAILED);
                if (a.on(-1, SettingsActivity.HOUSEHOLD)) LibraryPage.keepFocus(a, a::refresh); });
        });
    }
    /** One clear doorbell (and the camera beside it) is chosen by itself; the household can change it. Motion never is.
     *  True when the record changed. */
    static boolean autoSelect(JSONObject config, HaEntities.Snapshot snapshot, String room) {
        if (snapshot == null || snapshot.entities == null) return false;
        JSONArray decided = config.optJSONArray("decided"); boolean changed = false;
        for (String[] item : ITEMS) {
            String key = item[0]; if (!config.optString(key).isEmpty() || contains(decided, key) || !visible(key, room)) continue;
            HaEntities.Candidate only = HaEntities.choices(key, snapshot.entities, config.optString("door")).auto();
            if (only == null) continue;
            try { put(config, key, only.id, only.device); changed = true; } catch (Exception ignored) {}
        }
        return changed;
    }

    /**
     * The status card's first words: what happens on this TV now, in plain words. {@code door} is the chosen doorbell's
     * name (null when none), {@code found} whether a doorbell was found, {@code ring} whether it is Ring's, and
     * {@code silent} the Ring doorbells Home Assistant knows but isn't hearing from.
     */
    static String status(boolean saved, String haStatus, boolean tooLarge, String door, boolean found, boolean ring, List<String> silent) {
        if (!saved) return "Home Assistant isn't set up on this TV yet. Set it up on your phone, then your doorbell can show here.";
        if (haStatus == null) return "Checking Home Assistant…";
        if (!HaStatus.AUTHORISED.equals(haStatus)) return HaStatus.line(true, haStatus, Boolean.TRUE) + ". The doorbell can't show here until it is connected again.";
        if (door != null) return "Home Assistant is connected. When someone rings " + door + ", this TV shows who's there. Nothing else to set up in Home Assistant.";
        if (silent != null && !silent.isEmpty()) return "Home Assistant knows " + silent.get(0) + " but isn't hearing from Ring right now. In Home Assistant, open Settings > Devices & services > Ring and sign in again if it asks.";
        if (tooLarge) return "Home Assistant is connected, but has too many devices to list here. Choose a row, then Show everything to type a name.";
        if (found) return "Your " + (ring ? "Ring " : "") + "doorbell isn't set up on this TV yet. Choose it below; nothing to do in Home Assistant.";
        return NO_RING;
    }

    void build() {
        if (configStale) readConfig();
        if (snapshot == null) refresh();
        if (picking != null) { picker(); return; }
        // Drawn at once from what is known (no encrypted-store read on the main thread): the record as last read, and
        // whether Home Assistant is set up as last found (HubBuilder.known). Not known yet: neutral words, never a guess.
        JSONObject config = config(); String room = room(); Boolean savedKnown = haSaved != null ? haSaved : a.knownYes(HubBuilder.HA);
        boolean saved = savedKnown == null || savedKnown;
        String status = snapshot == null ? null : snapshot.status; List<HaEntities.Entity> entities = snapshot == null ? null : snapshot.entities;
        HaEntities.Choices doors = HaEntities.choices("door", entities, config.optString("door"));
        String door = config.optString("door").isEmpty() ? null : name(config, "door");
        // The status card: what happens now. No Home Assistant automation is needed for any of it.
        a.text(status(saved, status, snapshot != null && snapshot.tooLarge, door, !doors.best().isEmpty(), !doors.ring.isEmpty(), HaEntities.ringNotAnswering(entities)), 19).setFocusable(false);
        if (status != null && !HaStatus.AUTHORISED.equals(status) || !saved) {
            if (saved && status != null) a.text(HaStatus.explain(status), 15);
            a.button(saved ? "Sign in again on your phone" : "Set up on your phone", () -> a.expandTask(SettingsActivity.PHONE_HA));
            if (saved) a.button("Check again", () -> { snapshot = null; a.refresh(); });
        }

        a.section("Doorbell");
        row(config, "door", NOT_SET, DOOR_LINE);
        // "Motion at the door" is its own opt-in ("motion", off by default). A person choice saved by an older version keeps
        // its old meaning (a confirmed person only), shown here so it can be changed or switched off.
        row(config, "motion", OFF, PERSON_LINE);
        if (!config.optString("person").isEmpty()) row(config, "person", OFF, PERSON_ONLY_LINE);
        row(config, "camera", NOT_SET, CAMERA_LINE);
        a.button("Test the doorbell", () -> simulate("door", null, null));
        a.text(TEST_LINE, 15);
        // Each test shows the notice that choice really gives: movement, or a person.
        if (!config.optString("motion").isEmpty()) { String test = notice(config, "motion"); a.button("Test the " + test + " notice", () -> simulate("person", test, null)); }
        if (!config.optString("person").isEmpty()) a.button("Test the person notice", () -> simulate("person", "person", null));
        if (!FixtureFeed.listed(a)) { a.section("Football"); row(config, "calendar", NOT_SET, "Only needed if you'd rather use your own calendar than choose your team in Smart Home > Football."); }
        if (visible("xbox", room)) { a.section("Xbox (optional)"); row(config, "xbox", XBOX_NOT_SET, XBOX_LINE); }

        a.section("Smoke and carbon monoxide");
        boolean alarms = config.optBoolean("alarms", true); List<String> found = HaEntities.alarms(entities);
        // Owner exception to SET-053: switching alarms off takes the adult PIN and a confirmation; switching them on never does.
        a.button(alarmRow(alarms, entities == null ? -1 : found.size()), () -> {
            if (!known()) return;   // a moment: the record is being read
            if (!alarms) { saveFlag("alarms", true); return; }
            EditLock.ask(a, () -> new AlertDialog.Builder(a).setTitle("Switch alarms off on this TV?").setMessage("Smoke and carbon monoxide alarms will not appear on this TV. Home will show \"" + AlarmWatch.OFF_NOTICE + "\" until an adult switches them back on. Your detectors and their own alarms are not affected.")
                .setPositiveButton("Switch off", (d, w) -> saveFlag("alarms", false)).setNegativeButton("Keep them on", null).show());
        });
        if (alarms && !found.isEmpty()) a.text(String.join(", ", found), 15);
        a.text(ALARM_LINE, 15);
        // The household's own tests (SAFE-01, 04, 05): the real alarm screen, marked TEST; the rooms are examples.
        a.button("Test the alarm screen", () -> simulate("smoke", "on", "Kitchen"));
        a.button("Test a carbon monoxide alarm as well", () -> simulate("carbon_monoxide", "on", "Hallway"));
        a.button("Test a detector going offline", () -> simulate("smoke", "unavailable", "Landing"));
        a.button("End the alarm test", () -> simulate("end", null, null));

        a.section("Reminders");
        boolean reminders = config.optBoolean("reminders");
        a.button("Reminders from Home Assistant: " + (known() ? reminders ? "on" : "off" : CHECKING), () -> { if (known()) saveFlag("reminders", !reminders); });

        a.section("Showing over other apps");
        boolean overlay = Settings.canDrawOverlays(a);
        a.text(overlay ? "Alerts can appear over other apps on this TV." : "Alerts can't appear over other apps yet.", 17).setFocusable(false);
        if (!overlay) a.button("Allow alerts over other apps", () -> Launch.unlocked(a, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + a.getPackageName())), "Open this TV's special app access settings"));
        boolean stopped = a.getSharedPreferences(HouseholdSettings.PREFS, 0).getBoolean(AlarmWatch.STOPPED, false);
        if (stopped) a.button("Start household alerts", this::start);

        a.section("This TV");
        a.button("This TV: " + HaEntities.roomName(room), () -> open(ROOM));
        a.text(ROOM_LINE, 15);

        a.section("Start over");
        a.button("Forget these choices", () -> new AlertDialog.Builder(a).setTitle("Forget these choices?").setMessage("The doorbell, camera, calendar and Xbox choices on this TV are forgotten. Home Assistant itself is not changed.")
            .setPositiveButton("Forget", (d, w) -> { try { a.stopService(new Intent(a, HouseholdService.class)); } catch (RuntimeException ignored) {} forgetChoices(); }).setNegativeButton("Cancel", null).show());
    }
    /** The record forgotten on its own worker (after any save under way), then the page drawn again. */
    private void forgetChoices() {
        android.content.Context app = a.getApplicationContext();
        saves.execute(() -> { new Vault(app).forget("household"); HubBuilder.remember(app, HubBuilder.CALENDAR, 0);
            a.runOnUiThread(() -> { if (a.isDestroyed()) return; config = new JSONObject(); configStale = false; a.refresh(); }); });
    }
    /** "On — found 2 alarms in Home Assistant"; -1 while Home Assistant hasn't answered. */
    static String alarmRow(boolean on, int count) {
        if (!on) return "Off on this TV — choose to switch on";
        if (count < 0) return "On";
        return count == 0 ? "On — no alarms found in Home Assistant yet" : "On — found " + count + (count == 1 ? " alarm" : " alarms") + " in Home Assistant";
    }
    private void row(JSONObject config, String key, String empty, String line) {
        a.button(label(key) + ": " + (known() ? current(config, key, empty) : CHECKING), () -> { if (known()) open(key); });
        a.text(line, 15);
    }

    private void start() {
        a.getSharedPreferences(HouseholdSettings.PREFS, 0).edit().putBoolean(AlarmWatch.STOPPED, false).apply();
        if (!Settings.canDrawOverlays(a)) { a.note("Allow alerts over other apps first."); a.refresh(); return; }
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) { a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 8); return; }
        try { a.startForegroundService(new Intent(a, HouseholdService.class)); a.note("Household alerts started."); } catch (RuntimeException e) { a.note("Household alerts couldn't start."); }
        a.refresh();
    }

    /** The chosen item in plain words ("Front Door", "Front Door live view"), ticked when it answers; never its technical name. */
    private String current(JSONObject config, String key, String empty) {
        String id = config.optString(key); if (id.isEmpty()) return empty;
        HaEntities.Candidate c = candidate(config, key, id);
        if (c != null) return c.value + (c.responding ? TICK : " (not responding)");
        return name(config, key);
    }
    private HaEntities.Candidate candidate(JSONObject config, String key, String id) {
        if (snapshot == null || snapshot.entities == null) return null;
        HaEntities.Candidate c = HaEntities.choices(key, snapshot.entities, config.optString("door"), true).find(id);
        if (c != null) return c;
        for (HaEntities.Entity e : snapshot.entities) if (e.id.equals(id)) { String[] w = HaEntities.words(key, e); return new HaEntities.Candidate(e, w[0], w[1], w[2], false); }
        return null;
    }
    /** The chosen item's saved name, else its device as Home Assistant names it now. */
    private String name(JSONObject config, String key) {
        String id = config.optString(key);
        HaEntities.Candidate c = candidate(config, key, id); if (c != null) return c.device;
        JSONObject names = config.optJSONObject("names"); String name = names == null ? "" : names.optString(key);
        return name.isEmpty() ? HaEntities.pretty(id.substring(id.indexOf('.') + 1)) : name;
    }
    /** The notice a choice gives: "person" for a sensor or event that reports people, otherwise "motion". */
    private String notice(JSONObject config, String key) {
        if (key.equals("person")) return "person";
        HaEntities.Candidate c = candidate(config, key, config.optString(key));
        return c != null && c.label.endsWith(" — person") ? "person" : "motion";
    }
    static String label(String key) { for (String[] i : ITEMS) if (i[0].equals(key)) return i[1]; return key; }
    private static String title(String key) { if (ROOM.equals(key)) return "Which TV is this?"; for (String[] i : ITEMS) if (i[0].equals(key)) return i[2]; return key; }
    private static String line(String key) {
        switch (key) {
            case "door": return DOOR_LINE; case "motion": return PERSON_LINE; case "person": return PERSON_ONLY_LINE; case "camera": return CAMERA_LINE;
            case "xbox": return XBOX_LINE; case ROOM: return ROOM_LINE; default: return "Choose your fixtures calendar.";
        }
    }

    // --- The list, inside the same sheet (one panel at a time)

    private void open(String key) { picking = key; everything = false; a.redraw(); focus(TICK, true); }
    /** Back from a list: the page again, with the row that opened it in focus. True when a list was open. */
    boolean back() {
        if (picking == null) return false;
        String key = picking; picking = null; everything = false; a.redraw(); focus(rowStart(key), false); return true;
    }
    private static String rowStart(String key) { return ROOM.equals(key) ? "This TV: " : label(key) + ": "; }
    /** Focus the first row whose words start with (or, for the tick, end with) {@code words}. */
    private void focus(String words, boolean ending) {
        View v = find(a.sheet(), words, ending); if (v != null) v.requestFocus();
    }
    private static View find(View v, String words, boolean ending) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof Button && v.isFocusable()) { String t = ((Button) v).getText().toString(); if (ending ? t.split("\n")[0].endsWith(words) : t.startsWith(words)) return v; }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { View f = find(((ViewGroup) v).getChildAt(i), words, ending); if (f != null) return f; }
        return null;
    }

    private void picker() {
        String key = picking; JSONObject config = config(); String now = config.optString(key);
        a.text(title(key), 24).setFocusable(false);
        a.text(line(key), 15);
        if (ROOM.equals(key)) {
            String room = room();
            for (String[] r : HaEntities.ANDROID_ROOMS) a.button(r[1] + (r[0].equals(room) ? TICK : ""), () -> {
                a.getSharedPreferences(HouseholdSettings.PREFS, 0).edit().putString("room", r[0]).apply(); a.note("Saved. Home updates its shortcuts next time it opens."); back();
            });
            return;
        }
        List<HaEntities.Entity> entities = snapshot == null ? null : snapshot.entities;
        HaEntities.Choices choices = HaEntities.choices(key, entities, config.optString("door"));
        boolean doorbell = key.equals("door") || key.equals("motion") || key.equals("person") || key.equals("camera");
        if (snapshot == null) a.text("Reading Home Assistant…", 15);
        if (!choices.ring.isEmpty()) { a.section(key.equals("camera") ? "Ring cameras" : "Ring doorbells"); for (HaEntities.Candidate c : choices.ring) choice(key, c, now); }
        if (!choices.strong.isEmpty()) { a.section(choices.ring.isEmpty() ? "Best matches" : "Others"); for (HaEntities.Candidate c : choices.strong) choice(key, c, now); }
        if (choices.best().isEmpty() && entities != null) a.text(doorbell && HaEntities.choices("door", entities, "").best().isEmpty() ? NO_RING
            : key.equals("xbox") ? "No Xbox script found in Home Assistant." : "Nothing suitable found in Home Assistant.", 15);
        a.section("Other choices");
        a.button((optional(key) ? OFF : "None") + (now.isEmpty() ? TICK : ""), () -> pick(key, null));
        if (!everything) { a.button("Show everything", () -> { everything = true; a.redraw(); focus("Show fewer", false); }); return; }
        if (!choices.other.isEmpty()) { a.section(choices.otherHeading); for (HaEntities.Candidate c : choices.other) choice(key, c, now); }
        a.button("Type its name instead", () -> typeIt(key));
        a.button("Show fewer", () -> { everything = false; a.redraw(); focus("Show everything", false); });
    }
    /** One row of a list: its plain label, ticked when chosen; under "Show everything" its technical name, smaller and dimmer. */
    private void choice(String key, HaEntities.Candidate c, String now) {
        String title = c.label + (c.responding ? "" : " (not responding)") + (c.id.equals(now) ? TICK : "");
        Button b = a.button(title, () -> pick(key, c));
        if (!everything) return;
        SpannableStringBuilder s = new SpannableStringBuilder(title).append("\n"); int start = s.length(); s.append(c.id);
        s.setSpan(new RelativeSizeSpan(0.7f), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new Dimmer(), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setText(s); b.setContentDescription(title);
    }
    /** Secondary words in a row: the row's own colour (light, or dark when focused), dimmed. */
    private static final class Dimmer extends CharacterStyle { @Override public void updateDrawState(TextPaint p) { p.setAlpha(170); } }
    private static boolean optional(String key) { return key.equals("motion") || key.equals("person"); }
    /** Saved on the worker; the words, the remembered calendar answer and the way back to the page are as before. */
    private void pick(String key, HaEntities.Candidate c) {
        // Smart Home's row, remembered with the save itself (even when Settings has closed meanwhile).
        Saved calendar = key.equals("calendar") ? app -> HubBuilder.remember(app, HubBuilder.CALENDAR, c == null || c.id.isEmpty() ? 0 : 1) : null;
        change(config -> put(config, key, c == null ? "" : c.id, c == null ? "" : c.device), calendar, () -> {
            if (c == null) a.note(label(key) + ": " + (optional(key) ? "off" : "none"));
            else if (key.equals("motion") && !c.label.endsWith(" — person")) a.note("Saved. Movement also comes from cars, pets and passers-by, so a small notice may appear for them too.");
            else a.note("Saved: " + c.label);
            if (key.equals(picking)) back(); else if (a.on(-1, SettingsActivity.HOUSEHOLD)) a.refresh();
        });
    }
    /** Advanced only: the item's technical name, with the same validation as before. */
    private void typeIt(String key) {
        EditText field = new EditText(a); field.setSingleLine(true); field.setText(config().optString(key)); field.setSelectAllOnFocus(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS); field.setHint(HaEntities.domain(key) + ".");
        new AlertDialog.Builder(a).setTitle(title(key) + " (advanced)").setView(field).setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
            String v = field.getText().toString().trim();
            if (!HaEntities.valid(key, v)) { a.note("That name isn't one Home Assistant uses. Nothing was changed."); return; }
            Saved calendar = key.equals("calendar") ? app -> HubBuilder.remember(app, HubBuilder.CALENDAR, v.isEmpty() ? 0 : 1) : null;
            change(config -> put(config, key, v, v.isEmpty() ? "" : HaEntities.pretty(v.substring(v.indexOf('.') + 1))), calendar, () -> {
                a.note(v.isEmpty() ? label(key) + ": none" : "Saved."); if (key.equals(picking)) back(); else if (a.on(-1, SettingsActivity.HOUSEHOLD)) a.refresh(); });
        }).show();
    }
    /** Saved on the worker, then the page drawn again in place (as before, the same words when it can't be saved). */
    private void saveFlag(String key, boolean on) {
        // Home's "Alarms off on this TV" notice reads this mirror: written with the save itself, even if Settings closed.
        Saved shown = key.equals("alarms") ? app -> app.getSharedPreferences(HouseholdSettings.PREFS, 0).edit().putBoolean(AlarmWatch.SHOWN, on).apply() : null;
        change(config -> config.put(key, on), shown, () -> { if (a.on(-1, SettingsActivity.HOUSEHOLD)) a.refresh(); });
    }
    /** The household record keeps the ID HouseholdService reads, its plain name for display, and which items were decided. */
    static void put(JSONObject config, String key, String id, String name) throws Exception {
        config.put(key, id); JSONObject names = config.optJSONObject("names"); if (names == null) names = new JSONObject(); names.put(key, name); config.put("names", names);
        JSONArray decided = config.optJSONArray("decided"); if (decided == null) decided = new JSONArray(); if (!contains(decided, key)) decided.put(key); config.put("decided", decided);
    }
    static boolean contains(JSONArray list, String key) { if (list != null) for (int i = 0; i < list.length(); i++) if (key.equals(list.optString(i))) return true; return false; }

    /** The tests use HouseholdService's real path (the same card, toast and alarm screen), marked TEST. */
    private void simulate(String kind, String state, String name) {
        if (!Settings.canDrawOverlays(a)) { a.note("Allow alerts over other apps first, so the test can appear over them."); return; }
        try { a.startForegroundService(new Intent(a, HouseholdService.class).setAction("simulate").putExtra("kind", kind).putExtra("state", state).putExtra("name", name)); } catch (RuntimeException e) { a.note("The test couldn't start."); }
    }
}
