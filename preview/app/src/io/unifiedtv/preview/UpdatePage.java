package io.unifiedtv.preview;

/**
 * Settings &gt; Updates &amp; About &gt; Updates, inside the Settings sheet (launcher app only: the preview and the review
 * build never show it). One switch, "Check for updates", off by default, switched on by an adult (the adult PIN, if one is
 * set); when a newer Unified TV has been found, one calm row that installs it after the adult PIN (if one is set). What
 * happens is said in plain words: once a day, GitHub only, nothing installs without Android's own confirmation, and
 * settings stay. In Kids nothing here changes or installs anything: Kids are told to ask an adult.
 */
final class UpdatePage {
    /** The notification opens Settings here with this extra: the install row is pressed for the household. */
    static final String INSTALL = "installUpdate";
    static final String SWITCH = "Check for updates";
    static final String ASK_ADULT = "Ask an adult to install the update.";
    static final String ABOUT_WORDS = "Off unless you switch it on. When it is on, once a day Unified TV asks GitHub whether a newer Unified TV has been published and tells you here and in the TV's notifications. Installing asks for the adult PIN, if one is set. Nothing installs without you: Android asks you to confirm, and the first time it may ask you to allow installs from Unified TV. Your settings stay.";

    private final SettingsActivity a;
    UpdatePage(SettingsActivity a) { this.a = a; }

    void build() {
        a.section("Updates");
        boolean on = UpdateCheck.on(a);
        Updates.Offer offer = on ? UpdateCheck.saved(a) : null;
        if (Profiles.kids(a)) {
            a.text(offer != null ? "A newer Unified TV is ready. An adult can install it." : on ? "Unified TV looks for updates once a day." : "Checking for updates is off. An adult can switch it on.", 15);
            return;
        }
        // Switching it on is an adult setting (the adult PIN, if one is set); switching it off never needs the PIN.
        android.widget.CheckBox sw = a.toggle(SWITCH, Updates.ON, false, yes -> {});
        sw.setOnCheckedChangeListener(null);
        sw.setOnClickListener(v -> {
            boolean wanted = sw.isChecked();
            sw.setChecked(!wanted);   // nothing changes until it is allowed
            if (wanted) EditLock.ask(a, () -> switched(sw, true));
            else switched(sw, false);
        });
        if (on && offer != null) {
            if (UpdateCheck.installing) a.text("Downloading and checking Unified TV " + offer.version + "…", 18);
            else a.button(offer.words(), () -> EditLock.ask(a, this::install));
        }
        if (on) {
            String result = UpdateCheck.prefs(a).getString(Updates.RESULT, "");
            a.text((result.isEmpty() ? "" : result + " ") + Updates.lastLooked(UpdateCheck.prefs(a).getLong(Updates.LAST, 0), UpdateCheck.clock.getAsLong()), 15);
        }
        a.text(ABOUT_WORDS, 15);
    }

    private void switched(android.widget.CheckBox sw, boolean yes) {
        UpdateCheck.prefs(a).edit().putBoolean(Updates.ON, yes).apply();
        sw.setChecked(yes);
        if (yes) UpdateCheck.soon(a, () -> a.runOnUiThread(() -> { if (!a.isFinishing() && !a.isDestroyed()) a.refresh(); }));
        else UpdateCheck.forgetOffer(a);
        a.refresh();
    }

    /** Downloads, checks and hands the update to Android's installer; what happened is kept (UpdateCheck) and said here. */
    void install() {
        UpdateCheck.install(a, words -> a.runOnUiThread(() -> {
            if (!a.isFinishing() && !a.isDestroyed()) { a.note(words); a.refresh(); }
        }));
        a.refresh();
    }

    /** Settings opened from the notification: the install row, pressed (after the adult PIN, if one is set). Kids are told
     *  plainly to ask an adult. */
    static void asked(SettingsActivity a) {
        if (!Updates.offered(a.getPackageName()) || !UpdateCheck.on(a) || UpdateCheck.saved(a) == null) return;
        if (Profiles.kids(a)) { a.note(ASK_ADULT); return; }
        EditLock.ask(a, () -> new UpdatePage(a).install());
    }
}
