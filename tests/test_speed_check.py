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

# `dumpsys activity services <pkg>` on Android 10 and 11, with Unified TV's alert service running, and with none.
SERVICES_RUNNING = """ACTIVITY MANAGER SERVICES (dumpsys activity services)
  User 0 active services:
  * ServiceRecord{3f1a2b4 u0 io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.HouseholdService}
    intent={cmp=io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.HouseholdService}
    packageName=io.unifiedtv.launcher.devicecheck
    processName=io.unifiedtv.launcher.devicecheck
    isForeground=true foregroundId=42 foregroundNoti=Notification(channel=household ...)
    createTime=-2h3m10s startingBgTimeout=--
    startRequested=true delayedStop=false stopIfKilled=false callStart=true lastStartId=1
"""
SERVICES_OTHER_ONLY = """ACTIVITY MANAGER SERVICES (dumpsys activity services)
  User 0 active services:
  * ServiceRecord{77aa001 u0 io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.KidsGuardService}
    intent={cmp=io.unifiedtv.launcher.devicecheck/io.unifiedtv.preview.KidsGuardService}
"""
SERVICES_NONE = """ACTIVITY MANAGER SERVICES (dumpsys activity services)
  (nothing)
"""
SERVICES_PREVIEW = """  * ServiceRecord{1b2c3d4 u0 io.unifiedtv.preview/.HouseholdService}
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

    def test_the_alert_service_is_read_from_the_services_dump(self):
        self.assertTrue(sc.parse_alerts(SERVICES_RUNNING, PKG))
        self.assertTrue(sc.parse_alerts(SERVICES_PREVIEW, "io.unifiedtv.preview"), "the short form Android prints for the preview")
        self.assertFalse(sc.parse_alerts(SERVICES_NONE, PKG))
        self.assertFalse(sc.parse_alerts(SERVICES_OTHER_ONLY, PKG), "another Unified TV service is not the alerts")
        self.assertFalse(sc.parse_alerts(SERVICES_RUNNING, "io.unifiedtv.launcher"), "another build's service doesn't count")
        self.assertFalse(sc.parse_alerts("", PKG))
        self.assertIsNone(sc.parse_alerts(None, PKG), "no answer: not known")

    def test_version_and_median(self):
        self.assertEqual(sc.parse_version("    versionCode=5 minSdk=28\n    versionName=0.5-preview-devicecheck\n"), "0.5-preview-devicecheck")
        self.assertEqual(sc.median_ms([1300, None, 1100, 1200]), 1200)
        self.assertIsNone(sc.median_ms([None]))
        self.assertEqual(sc.starts_text([1300, 1100, 1200]), "1200 ms (1100, 1200, 1300)")


class FakeTv:
    """Answers like a TV and records every command, so the test can say what the check would run."""
    def __init__(self, home_is_this_app=False, alerts=False):
        self.device, self.commands, self.home_is_this_app, self.cold = DEVICE, [], home_is_this_app, 0
        # alerts: False (not set up), True (running, and back again once Unified TV opens), None (no answer),
        # "stays-off" (running, then gone after a force-stop)
        self.alerts, self.stopped = alerts, False

    def adb(self, *args, timeout=60):
        self.commands.append(("adb",) + args)
        return DEVICES if args == ("devices",) else ""

    def shell(self, *args, timeout=60):
        self.commands.append(args)
        if args[:1] == ("getprop",):
            return {"ro.product.model": "BRAVIA 4K VH2\n", "ro.build.version.release": "10\n", "ro.build.id": "QTG3.200305.006.S292\n"}[args[1]]
        if args[:2] == ("dumpsys", "package"):
            return "    versionName=0.5-preview-devicecheck\n"
        if args[:3] == ("dumpsys", "activity", "services"):
            if self.alerts is None:
                return None
            running = self.alerts is True or (self.alerts == "stays-off" and not self.stopped)
            return SERVICES_RUNNING if running else SERVICES_NONE
        if args[:2] == ("am", "force-stop"):
            self.stopped = True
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
    def run_check(self, tv, allow_cold=False):
        out = io.StringIO()
        with redirect_stdout(out):
            result = sc.measure(tv, PKG, 3, 10, wait_for_enter=lambda prompt: "", sleep=lambda s: None, allow_cold=allow_cold)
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

    def test_running_alerts_skip_cold_starts_and_nothing_is_stopped(self):
        tv = FakeTv(alerts=True)
        result, said = self.run_check(tv)
        self.assertFalse([c for c in tv.commands if c[:2] == ("am", "force-stop")], "no force-stop while alerts run")
        self.assertEqual(result["cold"], [])
        self.assertIn("Cold starts skipped: they would stop doorbell and alarm alerts", said)
        self.assertIn("--allow-cold-start", said)
        self.assertEqual(len(result["warm"]), 3, "warm starts are still measured")
        self.assertEqual(result["gfx"]["frames"], 284)
        self.assertEqual(result["mem"]["pss"], 67153)
        self.assertIn("Cold starts skipped", sc.table(result))
        self.assertIn("cold=skipped", sc.paste_line(result))
        self.assertEqual(tv.commands[4], ("dumpsys", "activity", "services", PKG), "the alerts are read before anything starts")

    def test_no_answer_about_the_alerts_counts_as_running(self):
        tv = FakeTv(alerts=None)
        result, said = self.run_check(tv)
        self.assertFalse([c for c in tv.commands if c[:2] == ("am", "force-stop")])
        self.assertIn("couldn't tell", said)
        self.assertIn("cold=skipped", sc.paste_line(result))

    def test_allow_cold_start_warns_then_opens_unified_tv_again_and_checks_the_alerts(self):
        tv = FakeTv(alerts=True)
        result, said = self.run_check(tv, allow_cold=True)
        self.assertIn("--allow-cold-start: each cold start stops Unified TV", said)
        self.assertLess(said.index("--allow-cold-start: each"), said.index("Cold start 1 of 3"), "warned before the first stop")
        stops = [i for i, c in enumerate(tv.commands) if c[:2] == ("am", "force-stop")]
        self.assertEqual(len(stops), 3)
        after = tv.commands[stops[-1] + 1:]
        self.assertEqual(after[0][:2], ("am", "start"), "the last cold start opens it")
        self.assertEqual(after[1][:2], ("am", "start"), "then it is opened again, so its alerts start again")
        self.assertEqual(after[2], ("dumpsys", "activity", "services", PKG), "and the alerts are checked")
        self.assertTrue(result["alerts_back"])
        self.assertIn("alerts are running again", said)
        self.assertEqual(result["cold"], [1834, 1834, 1834])

    def test_alerts_that_dont_come_back_are_said_plainly(self):
        result, said = self.run_check(FakeTv(alerts="stays-off"), allow_cold=True)
        self.assertFalse(result["alerts_back"])
        self.assertIn("didn't come back", said)
        self.assertIn("open Unified TV", said)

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
