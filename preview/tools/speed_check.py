#!/usr/bin/env python3
"""How quickly Unified TV starts and moves on a TV, measured from the owner's PC (docs/OWNER_TESTING.md, Speed check).

Standard library only, plus `adb` on PATH (or the ADB environment variable naming it). Safe by default:

    dumpsys activity services <package>     is Unified TV's doorbell and alarm service running? (read first)
    am force-stop <package>                 only this Unified TV build, before each cold start, and only when its
                                            doorbell and alarm alerts aren't running (or with --allow-cold-start)
    am start -W -n <package>/<Home>         cold starts, then warm starts after the remote's Home key
    dumpsys gfxinfo <package> reset         frame counters cleared, then you press Right along the dock for 10 s
    dumpsys gfxinfo <package>               janky frames and the 50th / 90th / 99th percentile frame times
    dumpsys meminfo <package>               total PSS and its main parts

A cold start stops Unified TV completely, and Android doesn't restart a stopped app's services by themselves: with
household alerts running, a cold start would leave doorbell and smoke or carbon monoxide alerts off until Unified TV
opened again. So when the alerts are running (or the check can't tell), cold starts are skipped and the check says why;
warm starts, frames and memory are still measured. --allow-cold-start measures them anyway: it warns first, and after
the cold starts it opens Unified TV again (which starts the alerts again) and checks they came back.

It never changes a TV setting, never stops or opens another app, never prints the TV's address or serial number, and
closes nothing it didn't open: if it had to connect to the TV it disconnects at the end, and Unified TV stays on screen.

Usage:
    speed_check.py --device HOST:PORT [--package io.unifiedtv.launcher.devicecheck] [--runs 3] [--seconds 10]
                   [--allow-cold-start]

At the end it prints one table and one line starting "SPEED" to paste back into the chat or an issue.
"""
import argparse
import os
import re
import statistics
import subprocess
import sys
import time

DEFAULT_PACKAGE = "io.unifiedtv.launcher.devicecheck"
HOME_ACTIVITY = "io.unifiedtv.preview.UnifiedPreviewActivity"
# Only Unified TV's own builds can be measured, so a typing slip can never force-stop another app.
PACKAGE_RE = re.compile(r"^io\.unifiedtv\.[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*$")
DEVICE_RE = re.compile(r"^[A-Za-z0-9.\-]+:\d{1,5}$")
# Doorbell, Ring and smoke/CO alerts (HouseholdService): a force-stop ends it until Unified TV opens again.
COLD_SKIPPED = "Cold starts skipped: they would stop doorbell and alarm alerts"
COLD_UNKNOWN = ("Cold starts skipped: the check couldn't tell whether doorbell and alarm alerts are running, "
                "and a cold start would stop them")
COLD_WARNING = ("--allow-cold-start: each cold start stops Unified TV, and with it doorbell and smoke or carbon monoxide "
                "alerts, until Unified TV opens again. The check opens it again straight after the cold starts.")


# --- pure parsing (unit-tested in tests/test_speed_check.py)

def valid_package(name):
    return bool(name) and bool(PACKAGE_RE.match(name))


def valid_device(device):
    """HOST:PORT, as `adb connect` takes it (a name or an IPv4 address, then the port)."""
    if not device or not DEVICE_RE.match(device):
        return False
    return 0 < int(device.rsplit(":", 1)[1]) < 65536


def parse_devices(listing, device):
    """`adb devices` output to the state adb has for this device ("device", "offline", "unauthorized"), or None."""
    for line in listing.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[0] == device:
            return parts[1]
    return None


def parse_connect(text):
    """`adb connect` output: "opened" (this check connected), "already" (it was connected before), or None (failed)."""
    low = (text or "").lower()
    if "already connected" in low:
        return "already"
    if "connected to" in low and "cannot" not in low and "failed" not in low:
        return "opened"
    return None


def parse_am_start(text):
    """`am start -W` output to {status, state, total, wait} (ms; state is COLD/WARM/HOT on Android 11+, else absent).

    No "TotalTime" (the activity was already in front, or the start failed): total is absent. "Warning: Activity not
    started" sets brought_to_front.
    """
    out = {}
    m = re.search(r"^Status:\s*(\w+)", text, re.M)
    if m:
        out["status"] = m.group(1)
    m = re.search(r"^LaunchState:\s*(\w+)", text, re.M)
    if m:
        out["state"] = m.group(1).upper()
    for key, name in (("TotalTime", "total"), ("WaitTime", "wait")):
        m = re.search(r"^%s:\s*(\d+)" % key, text, re.M)
        if m:
            out[name] = int(m.group(1))
    if re.search(r"Activity not started|brought to the front|delivered to currently running", text):
        out["brought_to_front"] = True
    if re.search(r"^Error", text, re.M):
        out["error"] = True
    return out


def parse_gfxinfo(text):
    """`dumpsys gfxinfo <pkg>` to {frames, janky, janky_pct, p50, p90, p95, p99} (ms); the first block only.

    Android 12+ also prints "Janky frames (legacy)": the first, current figure is the one read.
    """
    out = {}
    m = re.search(r"Total frames rendered:\s*(\d+)", text)
    if m:
        out["frames"] = int(m.group(1))
    m = re.search(r"^\s*Janky frames:\s*(\d+)\s*\(([\d.]+)%\)", text, re.M)
    if m:
        out["janky"] = int(m.group(1))
        out["janky_pct"] = float(m.group(2))
    for p in (50, 90, 95, 99):
        m = re.search(r"^\s*%dth percentile:\s*(\d+)ms" % p, text, re.M)
        if m:
            out["p%d" % p] = int(m.group(1))
    return out


def parse_meminfo(text):
    """`dumpsys meminfo <pkg>` to kB: pss, java, native, graphics, code (App Summary; older TVs: the table's rows)."""
    out = {}
    m = re.search(r"TOTAL PSS:\s+(\d+)", text) or re.search(r"^\s*TOTAL:\s+(\d+)", text, re.M)
    if m:
        out["pss"] = int(m.group(1))
    for label, key in (("Java Heap", "java"), ("Native Heap", "native"), ("Graphics", "graphics"), ("Code", "code")):
        m = re.search(r"^\s*" + re.escape(label) + r":\s+(\d+)", text, re.M)
        if m:
            out[key] = int(m.group(1))
    if "pss" not in out:
        m = re.search(r"^\s*TOTAL\s+(\d+)\s", text, re.M)
        if m:
            out["pss"] = int(m.group(1))
    if "native" not in out:
        m = re.search(r"^\s*Native Heap\s+(\d+)\s", text, re.M)
        if m:
            out["native"] = int(m.group(1))
    if "java" not in out:
        m = re.search(r"^\s*Dalvik Heap\s+(\d+)\s", text, re.M)
        if m:
            out["java"] = int(m.group(1))
    return out


def parse_version(text):
    """`dumpsys package <pkg>` to its versionName, or None."""
    m = re.search(r"versionName=(\S+)", text or "")
    return m.group(1) if m else None


def parse_alerts(text, package):
    """`dumpsys activity services <pkg>` to True (Unified TV's alert service is running), False (it isn't), or None (no
    answer to read). Android names the service by its full class, or as .HouseholdService for io.unifiedtv.preview."""
    if text is None:
        return None
    pattern = r"ServiceRecord\{[^}]*\s" + re.escape(package) + r"/(?:io\.unifiedtv\.preview)?\.HouseholdService\}"
    return bool(re.search(pattern, text))


def median_ms(values):
    values = [v for v in values if v is not None]
    return int(statistics.median(values)) if values else None


def mb(kb):
    return "%.1f MB" % (kb / 1024.0) if kb is not None else "?"


def starts_text(times):
    """[1200, 1100, 1300] to "1200 ms (1100, 1200, 1300)": the median, then every run in order of speed."""
    good = sorted(t for t in times if t is not None)
    if not good:
        return "not measured"
    return "%d ms (%s)" % (median_ms(good), ", ".join(str(t) for t in good))


def table(result):
    """The plain table, one row per measure."""
    rows = [("Cold start (median)", result.get("cold_note") or starts_text(result.get("cold", []))),
            ("Warm start (median)", result.get("warm_note") or starts_text(result.get("warm", [])))]
    g = result.get("gfx") or {}
    if g.get("frames"):
        rows.append(("Moving along the dock", "%d frames, %s%% janky" % (g["frames"], g.get("janky_pct", "?"))))
        rows.append(("Frame time 50th / 90th / 99th", "%s / %s / %s ms" % (g.get("p50", "?"), g.get("p90", "?"), g.get("p99", "?"))))
    else:
        rows.append(("Moving along the dock", "no frames drawn (was Unified TV on screen, and was Right pressed?)"))
    m = result.get("mem") or {}
    rows.append(("Memory (total PSS)", mb(m.get("pss")) if m.get("pss") is not None else "not read"))
    if m:
        rows.append(("  Java / native / graphics", "%s / %s / %s" % (mb(m.get("java")), mb(m.get("native")), mb(m.get("graphics")))))
    width = max(len(r[0]) for r in rows)
    lines = ["%s  %s" % ("Measure".ljust(width), "Result"), "%s  %s" % ("-" * width, "-" * 6)]
    lines += ["%s  %s" % (name.ljust(width), value) for name, value in rows]
    return "\n".join(lines)


def paste_line(result):
    """One line to paste back: the TV's model and Android version, the build, and every figure (no address, no serial)."""
    g, m = result.get("gfx") or {}, result.get("mem") or {}

    def v(x, unit=""):
        return "?" if x is None else "%s%s" % (x, unit)
    model = re.sub(r"\s+", "_", (result.get("model") or "?").strip())
    parts = ["SPEED", "tv=%s" % model, "android=%s" % v(result.get("android")), "build=%s" % v(result.get("build_id")),
             "pkg=%s" % v(result.get("package")), "version=%s" % v(result.get("version")),
             "cold=%s" % ("skipped" if result.get("cold_note") else v(median_ms(result.get("cold", [])), "ms")),
             "warm=%s" % ("na" if result.get("warm_note") else v(median_ms(result.get("warm", [])), "ms")),
             "frames=%s" % v(g.get("frames")), "janky=%s" % v(g.get("janky_pct"), "%"),
             "p50=%s" % v(g.get("p50"), "ms"), "p90=%s" % v(g.get("p90"), "ms"), "p99=%s" % v(g.get("p99"), "ms"),
             "pss=%s" % ("?" if m.get("pss") is None else "%.1fMB" % (m["pss"] / 1024.0))]
    return " ".join(parts)


# --- the TV (through the adb binary)

class Tv:
    def __init__(self, device, run=subprocess.run):
        self.device, self._run = device, run

    def adb(self, *args, timeout=60):
        cmd = [os.environ.get("ADB", "adb"), *args]
        try:
            p = self._run(cmd, capture_output=True, text=True, timeout=timeout)
        except (OSError, subprocess.TimeoutExpired):
            return None
        return (p.stdout or "") + (p.stderr or "") if p.returncode == 0 else None

    def shell(self, *args, timeout=60):
        return self.adb("-s", self.device, "shell", *args, timeout=timeout)


def connect(tv):
    """Uses the connection adb already has, or opens one. True when this check opened it (and so closes it)."""
    state = parse_devices(tv.adb("devices") or "", tv.device)
    if state == "device":
        return False
    if state == "unauthorized":
        sys.exit("The TV hasn't allowed this computer yet: accept \"Allow USB debugging?\" on the TV, then run this again.")
    if state is None:
        answer = tv.adb("connect", tv.device, timeout=30)
        how = parse_connect(answer)
        if how is None:
            sys.exit("adb could not reach the TV. Check network debugging is on, then run this again.")
        for _ in range(10):
            if parse_devices(tv.adb("devices") or "", tv.device) == "device":
                return how == "opened"
            time.sleep(1)
        if how == "opened":
            tv.adb("disconnect", tv.device)
        sys.exit("The TV answered but isn't ready: accept \"Allow USB debugging?\" on the TV, then run this again.")
    sys.exit("adb sees the TV as %s. Run this again in a moment." % state)


def start(tv, component):
    return parse_am_start(tv.shell("am", "start", "-W", "-n", component, timeout=90) or "")


def alerts_running(tv, package):
    """True, False or None (couldn't tell): see parse_alerts."""
    return parse_alerts(tv.shell("dumpsys", "activity", "services", package), package)


def cold_starts(tv, package, runs, allow, result, say, sleep):
    """The cold starts, only when they can't stop household alerts (or the owner allowed it); see the module's notes."""
    component = "%s/%s" % (package, HOME_ACTIVITY)
    alerts = alerts_running(tv, package)
    if alerts is not False and not allow:
        result["cold_note"] = COLD_SKIPPED if alerts else COLD_UNKNOWN
        say(result["cold_note"] + ". Warm starts, frames and memory are still measured.")
        say("(To measure cold starts anyway, run again with --allow-cold-start: alerts stop for a moment each time.)")
        return
    if alerts is not False:
        say(COLD_WARNING)
    for i in range(runs):
        say("Cold start %d of %d (Unified TV is stopped first; nothing else is)..." % (i + 1, runs))
        tv.shell("am", "force-stop", package)
        sleep(2)
        s = start(tv, component)
        result["cold"].append(s.get("total"))
        sleep(4)   # Home settles (its pictures and frames are made in the background)
    if alerts is False:
        return
    # Opening Unified TV starts its alerts again (Home does so as it starts); then check they are back.
    start(tv, component)
    sleep(5)
    back = alerts_running(tv, package)
    result["alerts_back"] = back
    if back:
        say("Doorbell and alarm alerts are running again.")
    else:
        say("Doorbell and alarm alerts didn't come back by themselves. On the TV, open Unified TV, then check "
            "Settings > Notifications & Doorbell > Household alerts.")


def measure(tv, package, runs, seconds, wait_for_enter=input, say=print, sleep=time.sleep, allow_cold=False):
    """Every measurement, in order; returns the result dict that table() and paste_line() print."""
    result = {"package": package, "cold": [], "warm": []}
    component = "%s/%s" % (package, HOME_ACTIVITY)
    result["model"] = (tv.shell("getprop", "ro.product.model") or "?").strip()
    result["android"] = (tv.shell("getprop", "ro.build.version.release") or "?").strip()
    result["build_id"] = (tv.shell("getprop", "ro.build.id") or "?").strip()
    result["version"] = parse_version(tv.shell("dumpsys", "package", package))
    say("TV: %s, Android %s (%s). Measuring %s %s." % (result["model"], result["android"], result["build_id"], package, result["version"] or ""))
    cold_starts(tv, package, runs, allow_cold, result, say, sleep)
    for i in range(runs):
        say("Warm start %d of %d (the remote's Home key, then Unified TV again)..." % (i + 1, runs))
        tv.shell("input", "keyevent", "KEYCODE_HOME")
        sleep(3)
        s = start(tv, component)
        if s.get("total") is None and s.get("brought_to_front"):
            result["warm_note"] = "not measured: the Home key opens this app (it is the TV's Home)"
            break
        result["warm"].append(s.get("total"))
        sleep(3)
    tv.shell("dumpsys", "gfxinfo", package, "reset")
    say("")
    say("Unified TV is on screen. When you're ready, press Enter here, then press Right along the dock on the remote")
    say("(again and again, or hold it) for %d seconds." % seconds)
    try:
        wait_for_enter("Press Enter to start... ")
    except EOFError:
        pass
    tv.shell("dumpsys", "gfxinfo", package, "reset")   # counted from the Enter, not from the instructions
    for left in range(seconds, 0, -1):
        say("  %2d s: press Right along the dock" % left)
        sleep(1)
    result["gfx"] = parse_gfxinfo(tv.shell("dumpsys", "gfxinfo", package) or "")
    say("Done: you can stop pressing.")
    result["mem"] = parse_meminfo(tv.shell("dumpsys", "meminfo", package) or "")
    return result


def main(argv=None):
    ap = argparse.ArgumentParser(description="Unified TV start-up and focus speed check over adb.")
    ap.add_argument("--device", required=True, help="the TV as adb connect takes it: HOST:PORT (never printed)")
    ap.add_argument("--package", default=DEFAULT_PACKAGE, help="the Unified TV build to measure (default: the review build)")
    ap.add_argument("--runs", type=int, default=3, help="cold and warm starts each (default 3)")
    ap.add_argument("--seconds", type=int, default=10, help="how long to press Right along the dock (default 10)")
    ap.add_argument("--allow-cold-start", action="store_true",
                    help="measure cold starts even while doorbell and alarm alerts run (they stop until Unified TV opens again)")
    a = ap.parse_args(argv)
    if not valid_device(a.device):
        sys.exit("--device takes the TV's address and port, as adb connect does: <the TV's address>:5555.")
    if not valid_package(a.package):
        sys.exit("--package must be a Unified TV build (io.unifiedtv...): this check never touches another app.")
    if not 1 <= a.runs <= 10 or not 5 <= a.seconds <= 60:
        sys.exit("--runs is 1 to 10 and --seconds 5 to 60.")
    tv = Tv(a.device)
    if tv.adb("version") is None:
        sys.exit("adb wasn't found. Put platform-tools on PATH, or set ADB to adb.exe's full path.")
    opened = connect(tv)
    try:
        listing = tv.shell("pm", "list", "packages", a.package) or ""
        if ("package:%s" % a.package) not in [line.strip() for line in listing.splitlines()]:
            sys.exit("%s isn't installed on this TV. Install the review build first (OWNER_TESTING.md)." % a.package)
        result = measure(tv, a.package, a.runs, a.seconds, allow_cold=a.allow_cold_start)
        print("")
        print(table(result))
        print("")
        print("Paste this line back:")
        print(paste_line(result))
    finally:
        if opened:
            tv.adb("disconnect", a.device)   # this check opened the connection, so it closes it


if __name__ == "__main__":
    main()
