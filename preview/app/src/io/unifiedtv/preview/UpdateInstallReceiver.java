package io.unifiedtv.preview;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/**
 * Android's installer answering an update Unified TV handed it (UpdateCheck; launcher app only, declared in
 * launcher/AndroidManifest.xml and not exported: only Android's own installer, through Unified TV's PendingIntent, reaches
 * it). "Needs your OK" opens Android's own confirmation, which the household answers; any other answer is kept as plain
 * words for Settings &gt; Updates &amp; About. It never installs anything itself.
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class) : legacy(intent);
            if (confirm != null) {
                try { c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; }
                catch (RuntimeException e) { /* falls through to the words below */ }
            }
            save(c, "Android couldn't show its install prompt. Nothing was installed.");
            return;
        }
        save(c, words(status));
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
