package io.unifiedtv.preview;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Settings &gt; Updates &amp; About &gt; Check for updates (launcher app only; docs/SIGNING.md): the pure rules. Which
 * GitHub release asset is a newer Unified TV, how often to look, and whether a downloaded APK may be handed to Android's
 * installer. Nothing here touches the network, files or Android; {@link UpdateCheck} does, through these rules.
 *
 * <ul>
 * <li>Only the household launcher ({@code io.unifiedtv.launcher}) offers it: never the preview, never a review build.</li>
 * <li>A release asset counts only when it is named {@code UnifiedTV-Launcher-<versionName>-<versionCode>.apk} (the name
 * preview/tools/sign_launcher.py gives a launcher signed with the household key), is no bigger than
 * {@link #MAX_APK_BYTES}, lives under this repository's own release downloads and has a higher versionCode than the
 * installed app. Drafts are ignored; prereleases count (every Unified TV release is one).</li>
 * <li>The name only chooses what to download. What may be installed is decided from the downloaded file itself
 * ({@link #refusal}): the launcher's package, a higher versionCode and the household's key: the installed app's own
 * signing certificate, or one it was rotated to ({@link #trusted}). Anything else is refused in plain words.</li>
 * </ul>
 */
final class Updates {
    private Updates() {}

    /** The one app that offers updates: the household launcher, signed with the durable key. */
    static final String LAUNCHER = "io.unifiedtv.launcher";
    /** Settings keys (HouseholdSettings.PREFS): the switch (off by default), the last look, and what it found. */
    static final String ON = "updates.check", LAST = "updates.lastCheck",
            FOUND_VERSION = "updates.version", FOUND_CODE = "updates.code", FOUND_URL = "updates.url", FOUND_SIZE = "updates.size",
            RESULT = "updates.result";
    /** At most one look a day. */
    static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** The largest APK downloaded (the launcher is about 30 MB); a bigger answer stops as soon as it passes this. */
    static final long MAX_APK_BYTES = 150L * 1024 * 1024;
    /** The largest list of releases read. */
    static final long MAX_LIST_BYTES = 1024L * 1024;
    /** The asset name sign_launcher.py writes. */
    static final Pattern ASSET = Pattern.compile("UnifiedTV-Launcher-([0-9A-Za-z._-]{1,40})-([0-9]{1,10})\\.apk");
    /** owner/name of a GitHub repository. */
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}");

    /** True only for the household launcher (not the preview, not a .devicecheck review build). */
    static boolean offered(String packageName) { return LAUNCHER.equals(packageName); }

    /** True when a look is due: never looked, or a day since the last (a clock that jumped a day either way counts too). */
    static boolean due(long last, long now) { return last <= 0 || Math.abs(now - last) >= DAY_MS; }

    /** GitHub's list of this repository's releases, newest first; null for a repository name that isn't plain. */
    static String releasesUrl(String repository) {
        return repository != null && REPOSITORY.matcher(repository).matches() ? "https://api.github.com/repos/" + repository + "/releases?per_page=20" : null;
    }

    /** A newer launcher found in a release. */
    static final class Offer {
        final String version, url, release;
        final long code, size;
        Offer(String version, long code, String url, long size, String release) {
            this.version = version; this.code = code; this.url = url; this.size = size; this.release = release;
        }
        /** "Unified TV 0.5-preview (482113) is ready – press to install". */
        String words() { return "Unified TV " + version + " (" + code + ") is ready – press to install"; }
    }

    /**
     * The newest launcher in GitHub's release list with a versionCode above {@code installedCode}, or null when there is
     * none (or the list can't be read). Only assets under {@code https://github.com/<repository>/releases/download/}.
     */
    static Offer pick(String json, long installedCode, String repository) {
        if (json == null || releasesUrl(repository) == null) return null;
        String prefix = "https://github.com/" + repository + "/releases/download/";
        Offer best = null;
        try {
            JSONArray releases = new JSONArray(json);
            for (int i = 0; i < releases.length(); i++) {
                JSONObject r = releases.optJSONObject(i);
                if (r == null || r.optBoolean("draft", false)) continue;
                JSONArray assets = r.optJSONArray("assets");
                if (assets == null) continue;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject a = assets.optJSONObject(j);
                    if (a == null) continue;
                    Matcher m = ASSET.matcher(a.optString("name", ""));
                    if (!m.matches()) continue;
                    long code;
                    try { code = Long.parseLong(m.group(2)); } catch (NumberFormatException e) { continue; }
                    long size = a.optLong("size", -1);
                    String url = a.optString("browser_download_url", "");
                    String state = a.optString("state", "uploaded");
                    if (code <= installedCode || size <= 0 || size > MAX_APK_BYTES || !"uploaded".equals(state)) continue;
                    if (!url.startsWith(prefix) || url.contains("..") || url.indexOf('?') >= 0) continue;
                    if (best == null || code > best.code) best = new Offer(m.group(1), code, url, size, r.optString("tag_name", ""));
                }
            }
        } catch (Exception unreadable) {
            return null;
        }
        return best;
    }

    /** The refusal for a download signed with another key: plain words that never suggest removing anything. */
    static final String OTHER_KEY = "This update isn't signed with this household's key, so it wasn't installed. Nothing has changed.";

    /**
     * Who signed a package, read the same way on both sides so like is compared with like. {@code current}: the signer or
     * signers now. {@code lineage}: for one signer, every certificate it has proven it may replace, oldest first and the
     * current one last (APK Signature Scheme v3 key rotation; just the current one when there was none). {@code legacy}:
     * read from Android's older {@code signatures} field, which names the oldest certificate of a rotated app.
     */
    static final class Signers {
        final List<byte[]> current, lineage;
        final boolean multiple, legacy;
        Signers(List<byte[]> current, List<byte[]> lineage, boolean multiple, boolean legacy) {
            this.current = current == null ? new ArrayList<>() : current;
            this.lineage = lineage == null || lineage.isEmpty() ? this.current : lineage;
            this.multiple = multiple || this.current.size() > 1; this.legacy = legacy;
        }
        /** Signers read only from their current certificates (no lineage). */
        static Signers of(List<byte[]> current) { return new Signers(current, null, false, false); }
        boolean empty() { return current.isEmpty(); }
    }

    /**
     * True when the download may replace the installed app, as Android itself decides: one signer each, and the installed
     * app's current certificate is the download's current one or one the download has proven it rotated from (its
     * lineage); several signers, the very same set.
     */
    static boolean trusted(Signers apk, Signers installed) {
        if (apk == null || installed == null || apk.empty() || installed.empty()) return false;
        if (apk.multiple || installed.multiple) return sameSigners(apk.current, installed.current);
        byte[] mine = installed.current.get(0);
        for (byte[] one : apk.lineage) if (Arrays.equals(mine, one)) return true;
        return Arrays.equals(mine, apk.current.get(0));
    }

    /** {@link #refusal(String, long, Signers, long, Signers, long)} for signers known only by their current certificates. */
    static String refusal(String apkPackage, long apkCode, List<byte[]> apkSigners, long installedCode, List<byte[]> installedSigners, long bytes) {
        return refusal(apkPackage, apkCode, apkSigners == null ? null : Signers.of(apkSigners), installedCode, installedSigners == null ? null : Signers.of(installedSigners), bytes);
    }

    /**
     * Why a downloaded APK must not be installed, in plain words, or null when it may be offered to Android's installer:
     * it must be the launcher, newer than the installed one, no bigger than the limit, and signed with this household's
     * key ({@link #trusted}). {@code apk} null or empty: its signature couldn't be read.
     */
    static String refusal(String apkPackage, long apkCode, Signers apk, long installedCode, Signers installed, long bytes) {
        if (bytes <= 0) return "The download was empty, so nothing was installed.";
        if (bytes > MAX_APK_BYTES) return "The download was larger than an update can be, so nothing was installed.";
        if (apkPackage == null) return "The download isn't an Android app Unified TV can read, so nothing was installed.";
        if (!LAUNCHER.equals(apkPackage)) return "The download is a different app (" + apkPackage + "), not Unified TV, so nothing was installed.";
        if (apkCode <= installedCode) return "The download isn't newer than the Unified TV you have, so nothing was installed.";
        if (apk == null || apk.empty()) return "Unified TV couldn't tell who signed the download, so nothing was installed.";
        if (installed == null || installed.empty()) return "Unified TV couldn't read its own signature, so nothing was installed.";
        if (!trusted(apk, installed)) return OTHER_KEY;
        return null;
    }

    /** True when both lists hold the same certificates (order doesn't matter). */
    static boolean sameSigners(List<byte[]> a, List<byte[]> b) {
        if (a.size() != b.size()) return false;
        List<byte[]> left = new ArrayList<>(b);
        outer:
        for (byte[] x : a) {
            for (int i = 0; i < left.size(); i++) if (Arrays.equals(x, left.get(i))) { left.remove(i); continue outer; }
            return false;
        }
        return left.isEmpty();
    }

    /** Copies {@code in} to {@code out}, stopping with an IOException as soon as it passes {@code limit} bytes. */
    static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] b = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(b)) != -1) {
            total += n;
            if (total > limit) throw new IOException("The download was larger than an update can be.");
            out.write(b, 0, n);
        }
        return total;
    }

    /** "Last looked today" style words for the Settings row: when, in days. */
    static String lastLooked(long last, long now) {
        if (last <= 0) return "Not looked yet.";
        long days = Math.max(0, (now - last) / DAY_MS);
        return days == 0 ? "Last looked today." : days == 1 ? "Last looked yesterday." : "Last looked " + days + " days ago.";
    }
}
