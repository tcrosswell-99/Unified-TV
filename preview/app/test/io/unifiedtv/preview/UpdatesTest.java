package io.unifiedtv.preview;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Check for updates (docs/SIGNING.md): which GitHub release asset is a newer launcher, the once-a-day rule, and every way a
 * downloaded APK is refused before Android's installer could see it. Pure: no network, no Android.
 */
public class UpdatesTest {
    static final String REPO = "owner-name/Unified-TV";
    static final String DOWNLOAD = "https://github.com/" + REPO + "/releases/download/";
    static final byte[] KEY = {1, 2, 3, 4}, OTHER = {9, 9, 9};

    static JSONObject asset(String name, long size, String url) throws Exception {
        return new JSONObject().put("name", name).put("size", size).put("browser_download_url", url).put("state", "uploaded");
    }
    static JSONObject release(String tag, boolean draft, JSONObject... assets) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject o : assets) a.put(o);
        return new JSONObject().put("tag_name", tag).put("draft", draft).put("prerelease", true).put("assets", a);
    }
    static String list(JSONObject... releases) { JSONArray a = new JSONArray(); for (JSONObject r : releases) a.put(r); return a.toString(); }

    @Test public void picksTheNewestProperlyNamedLauncherFromThisRepository() throws Exception {
        String json = list(
            release("android-preview-v0.7", true, asset("UnifiedTV-Launcher-0.7-900.apk", 30_000_000, DOWNLOAD + "android-preview-v0.7/UnifiedTV-Launcher-0.7-900.apk")),
            release("android-preview-v0.6", false,
                asset("UnifiedTV-Launcher-0.6-preview-600.apk", 30_000_000, DOWNLOAD + "android-preview-v0.6/UnifiedTV-Launcher-0.6-preview-600.apk"),
                asset("UnifiedTV-Launcher.apk", 30_000_000, DOWNLOAD + "android-preview-v0.6/UnifiedTV-Launcher.apk"),
                asset("UnifiedTV-Launcher-review.apk", 30_000_000, DOWNLOAD + "android-preview-v0.6/UnifiedTV-Launcher-review.apk"),
                asset("UnifiedTV-Preview.apk", 30_000_000, DOWNLOAD + "android-preview-v0.6/UnifiedTV-Preview.apk"),
                asset("UnifiedTV-Launcher-0.6-800.apk", Updates.MAX_APK_BYTES + 1, DOWNLOAD + "android-preview-v0.6/UnifiedTV-Launcher-0.6-800.apk"),
                asset("UnifiedTV-Launcher-0.6-700.apk", 30_000_000, "https://example.org/UnifiedTV-Launcher-0.6-700.apk"),
                asset("UnifiedTV-Launcher-0.6-750.apk", 30_000_000, "https://github.com/someone-else/Unified-TV/releases/download/x/UnifiedTV-Launcher-0.6-750.apk"),
                asset("UnifiedTV-Launcher-0.6-760.apk", 30_000_000, "http://github.com/" + REPO + "/releases/download/x/UnifiedTV-Launcher-0.6-760.apk")),
            release("android-preview-v0.5", false, asset("UnifiedTV-Launcher-0.5-preview-500.apk", 30_000_000, DOWNLOAD + "android-preview-v0.5/UnifiedTV-Launcher-0.5-preview-500.apk")));
        Updates.Offer o = Updates.pick(json, 400, REPO);
        assertNotNull(o);
        assertEquals("drafts, oversize files, other hosts, other repositories and plain HTTP are skipped", 600, o.code);
        assertEquals("0.6-preview", o.version);
        assertEquals("android-preview-v0.6", o.release);
        assertEquals("Unified TV 0.6-preview (600) is ready – press to install", o.words());
        assertEquals("the newest wins, not the first listed", 600, Updates.pick(json, 499, REPO).code);
        assertNull("nothing newer than what is installed", Updates.pick(json, 600, REPO));
        assertNull("an equal version is not an update", Updates.pick(list(release("v", false, asset("UnifiedTV-Launcher-0.5-500.apk", 1, DOWNLOAD + "v/UnifiedTV-Launcher-0.5-500.apk"))), 500, REPO));
    }

    @Test public void anUnreadableListOrRepositoryFindsNothing() {
        assertNull(Updates.pick("not json", 1, REPO));
        assertNull(Updates.pick("{}", 1, REPO));
        assertNull(Updates.pick(null, 1, REPO));
        assertNull(Updates.pick("[]", 1, "not a repository"));
        assertEquals("https://api.github.com/repos/" + REPO + "/releases?per_page=20", Updates.releasesUrl(REPO));
        assertNull(Updates.releasesUrl("../../etc"));
        assertNull(Updates.releasesUrl("owner/name?token=x"));
        assertNull(Updates.releasesUrl(null));
        assertNotNull("the build's own repository is a plain owner/name", Updates.releasesUrl(BuildConfig.UPDATE_REPOSITORY));
    }

    @Test public void onlyTheHouseholdLauncherOffersUpdates() {
        assertTrue(Updates.offered("io.unifiedtv.launcher"));
        assertFalse("never the preview", Updates.offered("io.unifiedtv.preview"));
        assertFalse("never a review build", Updates.offered("io.unifiedtv.launcher.devicecheck"));
        assertFalse(Updates.offered("io.unifiedtv.preview.devicecheck"));
        assertFalse(Updates.offered(null));
    }

    @Test public void atMostOnceADay() {
        long now = 1_800_000_000_000L, hour = 60L * 60 * 1000;
        assertTrue("never looked", Updates.due(0, now));
        assertFalse(Updates.due(now - hour, now));
        assertFalse(Updates.due(now - 23 * hour, now));
        assertTrue(Updates.due(now - 24 * hour, now));
        assertTrue("a clock that jumped back more than a day doesn't stop looking for ever", Updates.due(now + 25 * hour, now));
        assertFalse(Updates.due(now + hour, now));
        assertEquals("Not looked yet.", Updates.lastLooked(0, now));
        assertEquals("Last looked today.", Updates.lastLooked(now - hour, now));
        assertEquals("Last looked yesterday.", Updates.lastLooked(now - 30 * hour, now));
        assertEquals("Last looked 3 days ago.", Updates.lastLooked(now - 72 * hour, now));
    }

    static List<byte[]> keys(byte[]... k) { return Arrays.asList(k); }

    @Test public void aDownloadThatIsntTheSameNewerLauncherIsRefusedInPlainWords() {
        long size = 30_000_000;
        assertNull("the launcher, newer, same key: offered to Android", Updates.refusal(Updates.LAUNCHER, 6, keys(KEY), 5, keys(KEY), size));
        assertTrue(Updates.refusal("io.unifiedtv.preview", 6, keys(KEY), 5, keys(KEY), size).contains("different app"));
        assertTrue(Updates.refusal("io.unifiedtv.launcher.devicecheck", 6, keys(KEY), 5, keys(KEY), size).contains("different app"));
        assertTrue(Updates.refusal(null, 6, keys(KEY), 5, keys(KEY), size).contains("isn't an Android app"));
        assertTrue("lower", Updates.refusal(Updates.LAUNCHER, 4, keys(KEY), 5, keys(KEY), size).contains("isn't newer"));
        assertTrue("equal", Updates.refusal(Updates.LAUNCHER, 5, keys(KEY), 5, keys(KEY), size).contains("isn't newer"));
        String key = Updates.refusal(Updates.LAUNCHER, 6, keys(OTHER), 5, keys(KEY), size);
        assertEquals("This update isn't signed with this household's key, so it wasn't installed. Nothing has changed.", key);
        for (String never : new String[]{"remov", "uninstall", "settings"}) assertFalse("never suggests " + never, key.toLowerCase(java.util.Locale.ROOT).contains(never));
        assertNotNull("an extra signer is a different key", Updates.refusal(Updates.LAUNCHER, 6, keys(KEY, OTHER), 5, keys(KEY), size));
        assertTrue(Updates.refusal(Updates.LAUNCHER, 6, Collections.emptyList(), 5, keys(KEY), size).contains("couldn't tell who signed"));
        assertTrue(Updates.refusal(Updates.LAUNCHER, 6, null, 5, keys(KEY), size).contains("couldn't tell who signed"));
        assertTrue(Updates.refusal(Updates.LAUNCHER, 6, keys(KEY), 5, Collections.emptyList(), size).contains("its own signature"));
        assertTrue("oversize", Updates.refusal(Updates.LAUNCHER, 6, keys(KEY), 5, keys(KEY), Updates.MAX_APK_BYTES + 1).contains("larger"));
        assertTrue(Updates.refusal(Updates.LAUNCHER, 6, keys(KEY), 5, keys(KEY), 0).contains("empty"));
        assertTrue("each refusal says nothing was installed", Updates.refusal("x", 6, keys(KEY), 5, keys(KEY), size).endsWith("nothing was installed."));
        assertTrue(Updates.refusal(Updates.LAUNCHER, 6, keys(OTHER), 5, keys(KEY), size).endsWith("Nothing has changed."));
        assertTrue(Updates.sameSigners(keys(KEY, OTHER), keys(OTHER, KEY)));
        assertFalse(Updates.sameSigners(keys(KEY, KEY), keys(KEY, OTHER)));
    }

    static final byte[] OLD = {7, 7, 7, 1}, NEW = {7, 7, 7, 2};
    /** One signer, its lineage oldest first (current last), as UpdateCheck reads it from SigningInfo. */
    static Updates.Signers rotated(byte[]... lineage) { return new Updates.Signers(keys(lineage[lineage.length - 1]), keys(lineage), false, false); }

    /** Key rotation (APK Signature Scheme v3): an update signed with the household's new key, which proves it replaced the
     *  installed app's key, is accepted, as Android accepts it; the other way round, or with a stranger's key, it isn't. */
    @Test public void aRotatedKeyIsTheHouseholdsKeyToo() {
        long size = 30_000_000;
        Updates.Signers installedOld = Updates.Signers.of(keys(OLD)), installedNew = rotated(OLD, NEW);
        assertTrue("the installed key is in the download's lineage", Updates.trusted(rotated(OLD, NEW), installedOld));
        assertNull(Updates.refusal(Updates.LAUNCHER, 6, rotated(OLD, NEW), 5, installedOld, size));
        assertTrue("both already rotated: the same current key", Updates.trusted(rotated(OLD, NEW), installedNew));
        assertFalse("an older key can't replace the newer one", Updates.trusted(Updates.Signers.of(keys(OLD)), installedNew));
        assertFalse("a stranger's lineage that never held the household's key", Updates.trusted(rotated(OTHER, NEW), Updates.Signers.of(keys(KEY))));
        assertEquals(Updates.OTHER_KEY, Updates.refusal(Updates.LAUNCHER, 6, rotated(OTHER, NEW), 5, Updates.Signers.of(keys(KEY)), size));
        assertTrue("no rotation: the very same key", Updates.trusted(Updates.Signers.of(keys(KEY)), Updates.Signers.of(keys(KEY))));
    }

    @Test public void severalSignersMustBeTheSameSet() {
        Updates.Signers both = new Updates.Signers(keys(KEY, OTHER), null, true, false);
        assertTrue(Updates.trusted(new Updates.Signers(keys(OTHER, KEY), null, true, false), both));
        assertFalse("one of the two is not enough", Updates.trusted(Updates.Signers.of(keys(KEY)), both));
        assertFalse("an extra signer is a different key", Updates.trusted(both, Updates.Signers.of(keys(KEY))));
        assertFalse("nothing read is never trusted", Updates.trusted(Updates.Signers.of(Collections.emptyList()), Updates.Signers.of(keys(KEY))));
    }

    @Test public void theCopyStopsOncePastItsLimit() throws Exception {
        byte[] data = new byte[100_000];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(100_000, Updates.copy(new ByteArrayInputStream(data), out, 100_000));
        assertEquals(100_000, out.size());
        IOException e = assertThrows(IOException.class, () -> Updates.copy(new ByteArrayInputStream(data), new ByteArrayOutputStream(), 99_999));
        assertTrue(e.getMessage().startsWith("The download was larger"));
    }

    @Test public void theAssetNameIsTheOneTheSigningToolWrites() {
        assertTrue(Updates.ASSET.matcher("UnifiedTV-Launcher-0.5-preview-482113.apk").matches());
        assertFalse(Updates.ASSET.matcher("UnifiedTV-Launcher.apk").matches());
        assertFalse(Updates.ASSET.matcher("UnifiedTV-Launcher-review.apk").matches());
        assertFalse(Updates.ASSET.matcher("UnifiedTV-Launcher-0.5/../x-5.apk").matches());
    }
}
