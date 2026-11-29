package io.unifiedtv.preview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import java.util.function.BooleanSupplier;

/**
 * Android's installer answering an update Unified TV handed it (UpdateCheck; launcher app only, declared in
 * launcher/AndroidManifest.xml and not exported: only Android's own installer, through Unified TV's PendingIntent, reaches
 * it). "Needs your OK" opens Android's own confirmation, which the household answers; any other answer is kept as plain
 * words for Settings &gt; Updates &amp; About. It never installs anything itself.
 *
 * <p>Android 10 and later don't let an app open a screen while none of its own is in front. So the confirmation opens at
 * once only while a Unified TV screen is showing; otherwise one calm notification, "Unified TV update ready to confirm",
 * carries it, and the page says so. The page says Android is asking only once its prompt was really opened.
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    static final int CONFIRM_NOTICE = 7302;
    static final String CONFIRM_TITLE = "Unified TV update ready to confirm";
    static final String PROMPTED = "Android is asking you to confirm the update. The first time, it may ask you to allow installs from Unified TV: choose Allow, then confirm. Your settings stay.";
    static final String NOTIFIED = "The update is ready to confirm: choose \"" + CONFIRM_TITLE + "\" in the TV's notifications. Nothing installs until you confirm. Your settings stay.";
    static final String NO_PROMPT = "Android couldn't show its install prompt. Nothing was installed.";
    /** Whether a Unified TV screen is in front (the resumed count PreviewApp keeps through OwnVpn.SCREENS); tests replace it. */
    static volatile BooleanSupplier front = OwnVpn::foreground;

    @Override public void onReceive(Context c, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class) : legacy(intent);
            save(c, confirm == null ? NO_PROMPT : confirm(c, confirm));
            return;
        }
        // Android has answered: a confirmation still waiting in the notifications has nothing left to confirm.
        NotificationManager m = c.getSystemService(NotificationManager.class);
        if (m != null) try { m.cancel(CONFIRM_NOTICE); } catch (RuntimeException ignored) {}
        save(c, words(status));
    }

    /** Opens Android's prompt while Unified TV is in front, else posts it as a notification; returns the page's words. */
    static String confirm(Context c, Intent confirm) {
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (front.getAsBoolean()) {
            try { c.startActivity(confirm); return PROMPTED; }
            catch (RuntimeException e) { /* falls back to the notification */ }
        }
        return notifyConfirm(c, confirm) ? NOTIFIED : NO_PROMPT;
    }

    /** One calm notification whose press opens Android's own prompt. False when notifications can't be shown. */
    static boolean notifyConfirm(Context c, Intent confirm) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        if (m == null || !m.areNotificationsEnabled()) return false;
        try {
            m.createNotificationChannel(new NotificationChannel(UpdateCheck.CHANNEL, "Unified TV updates", NotificationManager.IMPORTANCE_LOW));
            PendingIntent tap = PendingIntent.getActivity(c, CONFIRM_NOTICE, confirm, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            m.notify(CONFIRM_NOTICE, new Notification.Builder(c, UpdateCheck.CHANNEL).setContentTitle(CONFIRM_TITLE)
                    .setContentText("Press to see Android's prompt. Nothing installs until you confirm.")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done).setCategory(Notification.CATEGORY_STATUS).setContentIntent(tap).setAutoCancel(true).build());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static Intent legacy(Intent intent) { return intent.getParcelableExtra(Intent.EXTRA_INTENT); }

    private static void save(Context c, String words) {
        UpdateCheck.prefs(c).edit().putString(Updates.RESULT, words).apply();
    }

    /** Android's answer in plain words. */
    static String words(int status) {
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS: return "Unified TV was updated. Your settings stayed.";
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "The update was cancelled. Nothing changed.";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "This TV doesn't allow Unified TV to install updates. Nothing changed.";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "Android refused the update because it doesn't match this Unified TV. Nothing changed.";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "The update file wasn't a complete app. Nothing changed.";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "There isn't enough room on this TV for the update. Nothing changed.";
            default: return "Android didn't install the update. Nothing changed.";
        }
    }
}
