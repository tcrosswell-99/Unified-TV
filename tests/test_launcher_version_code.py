"""preview/app/build.gradle: the launcher's versionCode comes from the HEAD commit's time (minutes since 1 January 2026,
UTC), not the wall clock, so a rebuild of the same commit has the same code and an old commit is never "newer"; the wall
clock stands in only without git. The preview keeps its fixed versionCode 5. docs/SIGNING.md says the same.

Run from the repository root: python3 -m unittest discover -s tests -v
"""
import re
import subprocess
import unittest
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GRADLE = (ROOT / "preview" / "app" / "build.gradle").read_text(encoding="utf-8")
SIGNING = (ROOT / "docs" / "SIGNING.md").read_text(encoding="utf-8")


class LauncherVersionCode(unittest.TestCase):
    def test_from_the_head_commit_time_with_the_clock_only_as_a_fallback(self):
        self.assertIn("'git', 'log', '-1', '--format=%ct'", GRADLE)
        self.assertRegex(GRADLE, r"def launcherMillis = headSeconds > 0 \? headSeconds \* 1000L : System\.currentTimeMillis\(\)")
        self.assertIn("java.time.Instant.parse('2026-01-01T00:00:00Z')", GRADLE)
        self.assertEqual(1, GRADLE.count("System.currentTimeMillis()"), "the wall clock only as the fallback")
        self.assertIn("launcher { dimension 'app'; applicationId 'io.unifiedtv.launcher'; versionCode launcherCode", GRADLE)

    def test_the_preview_keeps_version_code_5(self):
        self.assertRegex(GRADLE, r"defaultConfig \{[^}]*versionCode 5;")

    def test_this_checkout_gives_a_code_in_range(self):
        try:
            out = subprocess.run(["git", "log", "-1", "--format=%ct"], cwd=ROOT, capture_output=True, text=True, timeout=30)
        except (OSError, subprocess.TimeoutExpired):
            self.skipTest("git isn't available here")
        if out.returncode != 0 or not re.fullmatch(r"[0-9]{9,12}", out.stdout.strip()):
            self.skipTest("no commit to read")
        epoch = int(datetime(2026, 1, 1, tzinfo=timezone.utc).timestamp())
        code = max(6, (int(out.stdout.strip()) - epoch) // 60)
        self.assertLess(code, 2 ** 31 - 1, "an Android versionCode is an int")

    def test_signing_md_says_it_is_the_commit_time(self):
        self.assertIn("the time of the commit it was built from", SIGNING)
        self.assertNotIn("versionCode is the build time", SIGNING)


if __name__ == "__main__":
    unittest.main()
