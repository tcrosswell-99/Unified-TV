"""preview/tools/speed_check.py: the owner's start-up and focus speed check reads am, dumpsys and adb text correctly,
and only ever runs read-only commands against Unified TV's own build. Nothing here talks to a TV: the samples below
are the layouts Android 10 and 11 print, with made-up numbers.

Run from the repository root: python3 -m unittest discover -s tests -v
"""
import importlib.util
import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("speed_check", ROOT / "preview" / "tools" / "speed_check.py")
sc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sc)

PKG = "io.unifiedtv.launcher.devicecheck"
DEVICE = "tv.example:5555"

# Android 11 (the TCL): LaunchState is printed.
AM_COLD_11 = """Starting: Intent { cmp=io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.UnifiedPreviewActivity }
Status: ok
LaunchState: COLD
Activity: io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.UnifiedPreviewActivity
TotalTime: 1834
WaitTime: 1851
Complete
"""
# Android 10 (the Sony): ThisTime, no LaunchState.
AM_WARM_10 = """Starting: Intent { cmp=io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.UnifiedPreviewActivity }
Status: ok
Activity: io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.UnifiedPreviewActivity
ThisTime: 412
TotalTime: 412
WaitTime: 430
Complete
"""
AM_IN_FRONT = """Starting: Intent { cmp=io.unifiedtv.launcher/io.unifiedtv.preview.UnifiedPreviewActivity }
Warning: Activity not started, intent has been delivered to currently running top-most instance.
Status: ok
Activity: io.unifiedtv.launcher/io.unifiedtv.preview.UnifiedPreviewActivity
WaitTime: 12
Complete
"""

# Android 12+ adds a "(legacy)" line after the current figure; the first is the one read.
GFXINFO = """Applications Graphics Acceleration Info:
Uptime: 81234567 Realtime: 81234567

** Graphics info for pid 4321 [io.unifiedtv.launcher.devicecheck] **

Stats since: 81220000000000ns
Total frames rendered: 284
Janky frames: 31 (10.92%)
Janky frames (legacy): 40 (14.08%)
50th percentile: 9ms
90th percentile: 18ms
95th percentile: 23ms
99th percentile: 41ms
Number Missed Vsync: 4
Number High input latency: 2
Number Slow UI thread: 20
Number Slow bitmap uploads: 1
Number Slow issue draw commands: 6
Number Frame deadline missed: 31
HISTOGRAM: 5ms=10 6ms=40 7ms=50

Profile data in ms:

	io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.UnifiedPreviewActivity/android.view.ViewRootImpl@1a2b3c (visibility=0)
View hierarchy:
"""
GFXINFO_IDLE = """** Graphics info for pid 4321 [io.unifiedtv.launcher.devicecheck] **

Stats since: 81220000000000ns
Total frames rendered: 0
Janky frames: 0 (0.00%)
50th percentile: 0ms
90th percentile: 0ms
95th percentile: 0ms
99th percentile: 0ms
"""

MEMINFO = """Applications Memory Usage (in Kilobytes):
Uptime: 81234567 Realtime: 81234567

** MEMINFO in pid 4321 [io.unifiedtv.launcher.devicecheck] **
                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free
                ------   ------   ------   ------   ------   ------   ------   ------
  Native Heap    35364    35300        0      120    37024    49152    41213     7938
  Dalvik Heap     5120     5072        0       60     9876    12288     6144     6144
        TOTAL    67153    52248     5552      223   111312    61440    47357    14082

 App Summary
                       Pss(KB)                        Rss(KB)
                        ------                         ------
           Java Heap:     7692                          21108
         Native Heap:    35364                          37024
                Code:     9068                          33620
               Stack:      468                            476
            Graphics:     6292                           6292
       Private Other:     2916
              System:     5353

           TOTAL PSS:    67153            TOTAL RSS:   111312       TOTAL SWAP PSS:      223
"""
MEMINFO_OLD = """** MEMINFO in pid 99 [io.unifiedtv.preview] **
                   Pss  Private  Private  Swapped     Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty     Size    Alloc     Free
  Native Heap    30000    29900        0        0    40000    35000     5000
  Dalvik Heap     6000     5900        0        0    12000     6000     6000
        TOTAL    58000    50000     4000        0    52000    41000    11000
"""

DEVICES = """List of devices attached
tv.example:5555\tdevice
other.example:5555\toffline

"""


class ParsingTest(unittest.TestCase):
    def test_am_start_cold_on_android_11(self):
        self.assertEqual(sc.parse_am_start(AM_COLD_11), {"status": "ok", "state": "COLD", "total": 1834, "wait": 1851})

    def test_am_start_on_android_10_without_launch_state(self):
        self.assertEqual(sc.parse_am_start(AM_WARM_10), {"status": "ok", "total": 412, "wait": 430})

    def test_an_app_already_in_front_has_no_start_time(self):
        r = sc.parse_am_start(AM_IN_FRONT)
        self.assertNotIn("total", r)
        self.assertTrue(r["brought_to_front"])

    def test_gfxinfo_reads_the_current_jank_figure_and_percentiles(self):
        self.assertEqual(sc.parse_gfxinfo(GFXINFO),
                         {"frames": 284, "janky": 31, "janky_pct": 10.92, "p50": 9, "p90": 18, "p95": 23, "p99": 41})

    def test_meminfo_summary_and_older_table(self):
        self.assertEqual(sc.parse_meminfo(MEMINFO), {"pss": 67153, "java": 7692, "native": 35364, "graphics": 6292, "code": 9068})
        self.assertEqual(sc.parse_meminfo(MEMINFO_OLD), {"pss": 58000, "native": 30000, "java": 6000})
        self.assertEqual(sc.parse_meminfo(""), {})

    def test_adb_devices_and_connect(self):
        self.assertEqual(sc.parse_devices(DEVICES, DEVICE), "device")
        self.assertEqual(sc.parse_devices(DEVICES, "other.example:5555"), "offline")
        self.assertIsNone(sc.parse_devices(DEVICES, "missing.example:5555"))
        self.assertEqual(sc.parse_connect("connected to tv.example:5555\n"), "opened")
        self.assertEqual(sc.parse_connect("already connected to tv.example:5555\n"), "already")
        self.assertIsNone(sc.parse_connect("failed to connect to tv.example:5555: Connection refused\n"))
        self.assertIsNone(sc.parse_connect("cannot connect to tv.example:5555: No route to host\n"))
        self.assertIsNone(sc.parse_connect(None))

    def test_only_unified_tv_packages_and_a_host_and_port(self):
        for ok in ("io.unifiedtv.launcher.devicecheck", "io.unifiedtv.launcher", "io.unifiedtv.preview"):
            self.assertTrue(sc.valid_package(ok), ok)
        for bad in ("com.google.android.tvlauncher", "io.unifiedtv", "io.unifiedtv.launcher; reboot", "", None):
            self.assertFalse(sc.valid_package(bad), bad)
        self.assertTrue(sc.valid_device(DEVICE))
        for bad in ("tv.example", "tv.example:0", "tv.example:99999", "tv.example:5555 shell reboot", "", None):
            self.assertFalse(sc.valid_device(bad), bad)

    def test_version_and_median(self):
        self.assertEqual(sc.parse_version("    versionCode=5 minSdk=28\n    versionName=0.5-preview-devicecheck\n"), "0.5-preview-devicecheck")
        self.assertEqual(sc.median_ms([1300, None, 1100, 1200]), 1200)
        self.assertIsNone(sc.median_ms([None]))
        self.assertEqual(sc.starts_text([1300, 1100, 1200]), "1200 ms (1100, 1200, 1300)")


class FakeTv:
    """Answers like a TV and records every command, so the test can say what the check would run."""
    def __init__(self, home_is_this_app=False):
        self.device, self.commands, self.home_is_this_app, self.cold = DEVICE, [], home_is_this_app, 0

    def adb(self, *args, timeout=60):
        self.commands.append(("adb",) + args)
        return DEVICES if args == ("devices",) else ""

    def shell(self, *args, timeout=60):
        self.commands.append(args)
        if args[:1] == ("getprop",):
            return {"ro.product.model": "BRAVIA 4K VH2\n", "ro.build.version.release": "10\n", "ro.build.id": "QTG3.200305.006.S292\n"}[args[1]]
        if args[:2] == ("dumpsys", "package"):
            return "    versionName=0.5-preview-devicecheck\n"
        if args[:2] == ("am", "start"):
            if self.cold < 3:
                self.cold += 1
                return AM_COLD_11
            return AM_IN_FRONT if self.home_is_this_app else AM_WARM_10
        if args == ("dumpsys", "gfxinfo", PKG):
            return GFXINFO
        if args[:2] == ("dumpsys", "meminfo"):
            return MEMINFO
        return ""


class MeasureTest(unittest.TestCase):
    def run_check(self, tv):
        out = io.StringIO()
        with redirect_stdout(out):
            result = sc.measure(tv, PKG, 3, 10, wait_for_enter=lambda prompt: "", sleep=lambda s: None)
        return result, out.getvalue()

    def test_the_whole_check_reads_and_prints_one_table_and_one_line(self):
        tv = FakeTv()
        result, said = self.run_check(tv)
        self.assertEqual(result["cold"], [1834, 1834, 1834])
        self.assertEqual(result["warm"], [412, 412, 412])
        self.assertEqual(result["gfx"]["janky_pct"], 10.92)
        self.assertEqual(result["mem"]["pss"], 67153)
        self.assertIn("press Right along the dock", said)
        text = sc.table(result)
        for part in ("Cold start (median)", "1834 ms", "412 ms", "284 frames, 10.92% janky", "9 / 18 / 41 ms", "65.6 MB"):
            self.assertIn(part, text)
        line = sc.paste_line(result)
        self.assertEqual(line, "SPEED tv=BRAVIA_4K_VH2 android=10 build=QTG3.200305.006.S292 pkg=%s "
                               "version=0.5-preview-devicecheck cold=1834ms warm=412ms frames=284 janky=10.92%% "
                               "p50=9ms p90=18ms p99=41ms pss=65.6MB" % PKG)
        for printed in (said, text, line):
            self.assertNotIn(DEVICE, printed)
            self.assertNotIn("tv.example", printed)

    def test_read_only_and_only_this_app(self):
        tv = FakeTv()
        self.run_check(tv)
        stopped = [c for c in tv.commands if c[:2] == ("am", "force-stop")]
        self.assertEqual(stopped, [("am", "force-stop", PKG)] * 3, "force-stop only for this build, once per cold start")
        started = [c for c in tv.commands if c[:2] == ("am", "start")]
        self.assertTrue(started and all(c[-1] == PKG + "/" + sc.HOME_ACTIVITY for c in started))
        for c in tv.commands:
            joined = " ".join(c)
            for banned in ("settings put", "pm disable", "pm uninstall", "pm clear", "pm enable", "appops set", "reboot",
                           "cmd package set-home", "svc ", "kill", "ro.serialno", "uninstall"):
                self.assertNotIn(banned, joined, joined)
            if c[0] == "input":
                self.assertEqual(c, ("input", "keyevent", "KEYCODE_HOME"), "only the remote's Home key, for a warm start")
            if c[0] == "dumpsys" and c[1] in ("gfxinfo", "meminfo", "package"):
                self.assertEqual(c[2], PKG)

    def test_when_the_app_is_the_tvs_home_warm_start_says_why(self):
        result, _ = self.run_check(FakeTv(home_is_this_app=True))
        self.assertEqual(result["warm"], [])
        self.assertIn("not measured", sc.table(result))
        self.assertIn("warm=na", sc.paste_line(result))

    def test_no_frames_says_so_plainly(self):
        result = {"cold": [1000], "warm": [300], "gfx": sc.parse_gfxinfo(GFXINFO_IDLE), "mem": {}}
        self.assertIn("no frames drawn", sc.table(result))
        self.assertIn("frames=0", sc.paste_line(result))

    def test_bad_arguments_stop_before_adb_runs(self):
        for argv in (["--device", "tv.example"], ["--device", DEVICE, "--package", "com.android.settings"],
                     ["--device", DEVICE, "--runs", "0"]):
            with self.assertRaises(SystemExit):
                sc.main(argv)


if __name__ == "__main__":
    unittest.main()
