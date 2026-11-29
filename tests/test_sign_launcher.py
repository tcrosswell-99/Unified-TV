"""preview/tools/sign_launcher.py: signing the household launcher on the owner's own computer (docs/SIGNING.md, OD-08).

Pure parts only: argument handling (a password is never an argument), the password never printed, the fingerprint
check, the package refusal, the pinned build-tools check and the safe extraction. No Java, no network, no TV, no key.

Run from the repository root: python3 -m unittest discover -s tests -v
"""
import contextlib
import hashlib
import importlib.util
import io
import os
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "preview" / "tools"
sys.path.insert(0, str(TOOLS))
spec = importlib.util.spec_from_file_location("sign_launcher", TOOLS / "sign_launcher.py")
sl = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sl)

FP = "ab" * 32
FP_COLONS = ":".join(["AB"] * 32)
SECRET = "correct-horse-battery-staple-9f8e7d"


class Arguments(unittest.TestCase):
    def test_one_apk_and_known_options(self):
        o = sl.parse_args(["UnifiedTV-Launcher.apk", "--out", "signed", "--install", "--fingerprint", FP_COLONS])
        self.assertEqual("UnifiedTV-Launcher.apk", o["apk"])
        self.assertEqual("signed", o["out"])
        self.assertTrue(o["install"])
        self.assertFalse(o["check_only"])
        o = sl.parse_args(["--key-dir=~/Elsewhere", "a.apk"])
        self.assertEqual(os.path.expanduser("~/Elsewhere"), o["key_dir"])
        self.assertTrue(sl.parse_args(["a.apk"])["key_dir"].endswith("UnifiedTV-signing"))

    def test_a_password_is_never_an_argument(self):
        for flag in ("--password", "--pass", "--ks-pass", "--key-pass", "--storepass", "--keypass", "--secret", "-p", "--pwd"):
            for argv in ([flag, SECRET, "a.apk"], [f"{flag}={SECRET}", "a.apk"]):
                if flag == "-p":
                    with self.assertRaises(sl.Refused):
                        sl.parse_args(argv)
                    continue
                with self.assertRaises(sl.Refused) as caught:
                    sl.parse_args(argv)
                self.assertIn("never given on the command line", str(caught.exception))
                self.assertNotIn(SECRET, str(caught.exception))
        # The password FILE is a path, which is fine.
        self.assertEqual("pw.txt", sl.parse_args(["a.apk", "--password-file", "pw.txt"])["password_file"])

    def test_usage_mistakes(self):
        for argv in ([], ["a.apk", "b.apk"], ["a.apk", "--check-only"], ["a.apk", "--out"], ["a.apk", "--frobnicate"],
                     ["a.apk", "--fingerprint", "not-a-hash"]):
            with self.assertRaises(sl.Refused):
                sl.parse_args(argv)

    def test_main_prints_usage_without_echoing_a_password(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(2, sl.main(["a.apk", "--password", SECRET]))
        self.assertNotIn(SECRET, out.getvalue())


class Password(unittest.TestCase):
    def test_read_from_the_file_or_a_hidden_prompt_never_printed(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "password.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write(SECRET + "\n")
            out = io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                self.assertEqual(SECRET, sl.read_password(path))
                prompts = []
                self.assertEqual(SECRET, sl.read_password(None, prompt=lambda words: prompts.append(words) or SECRET))
            self.assertNotIn(SECRET, out.getvalue())
            self.assertIn("isn't shown", prompts[0])
            self.assertNotIn(SECRET, prompts[0])

    def test_no_password_signs_nothing(self):
        with self.assertRaises(sl.Refused):
            sl.read_password(None, prompt=lambda words: "  ")
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "password.txt")
            open(path, "w").close()
            with self.assertRaises(sl.Refused):
                sl.read_password(path)

    def test_the_default_password_file_is_the_key_folders_twin(self):
        with tempfile.TemporaryDirectory() as d:
            keys = os.path.join(d, "UnifiedTV-signing")
            opts = sl.parse_args(["a.apk", "--key-dir", keys])
            self.assertIsNone(sl.password_path(opts), "no file: a hidden prompt")
            os.makedirs(keys + "-password")
            with open(os.path.join(keys + "-password", "password.txt"), "w") as f:
                f.write(SECRET)
            self.assertEqual(os.path.join(keys + "-password", "password.txt"), sl.password_path(opts))
            with self.assertRaises(sl.Refused):
                sl.password_path(sl.parse_args(["a.apk", "--password-file", os.path.join(d, "missing.txt")]))

    def test_scrub_and_the_signing_command(self):
        self.assertEqual("bad [hidden] here", sl.scrub(f"bad {SECRET} here", SECRET))
        self.assertEqual("as is", sl.scrub("as is", ""))
        cmd = sl.sign_command("java", "apksigner.jar", "key.p12", "in.apk", "out.apk")
        self.assertNotIn(SECRET, " ".join(cmd))
        self.assertIn(f"env:{sl.PASSWORD_ENV}", cmd, "apksigner reads the password from its own environment")
        self.assertEqual(cmd[cmd.index("--ks-key-alias") + 1], "unifiedtv-preview")
        self.assertEqual("out.apk", cmd[cmd.index("--out") + 1])


class Fingerprint(unittest.TestCase):
    def test_keytool_and_apksigner_spellings_compare_equal(self):
        self.assertEqual(FP, sl.normalise_fingerprint(FP_COLONS))
        self.assertEqual(FP, sl.normalise_fingerprint(" " + FP.upper() + "\n"))
        self.assertEqual("", sl.normalise_fingerprint("AB:CD"))
        self.assertEqual("", sl.normalise_fingerprint(None))

    def test_read_from_what_make_preview_key_recorded(self):
        readme = ("Unified TV launcher signing key (keystore only). The password is NOT here.\n"
                  f"Certificate SHA-256: {FP_COLONS}\n")
        local = f"Certificate SHA-256 (public, safe to share): {FP_COLONS}\n"
        self.assertEqual(FP, sl.recorded_fingerprint([readme]))
        self.assertEqual(FP, sl.recorded_fingerprint(["", local]))
        self.assertEqual("", sl.recorded_fingerprint(["nothing here", ""]))

    def test_only_the_recorded_key_passes(self):
        good = f"Verifies\nSigner #1 certificate DN: CN=Unified TV Preview\nSigner #1 certificate SHA-256 digest: {FP}\n"
        self.assertIsNone(sl.check_signer(good, FP_COLONS))
        with self.assertRaises(sl.Refused) as caught:
            sl.check_signer(good.replace(FP, "cd" * 32), FP)
        self.assertIn("not the one recorded", str(caught.exception))
        with self.assertRaises(sl.Refused):
            sl.check_signer("Verifies\n", FP)
        with self.assertRaises(sl.Refused):
            sl.check_signer(good + f"Signer #2 certificate SHA-256 digest: {FP}\n", FP)


class Package(unittest.TestCase):
    def test_only_the_household_launcher_is_signed(self):
        self.assertIsNone(sl.check_identity({"package": "io.unifiedtv.launcher", "version_code": 482113, "version_name": "0.5-preview"}))
        for pkg, words in (("io.unifiedtv.preview", "preview is never signed"),
                           ("io.unifiedtv.launcher.devicecheck", "review build"),
                           ("com.example.other", "only the Unified TV launcher"),
                           ("", "not readable")):
            with self.assertRaises(sl.Refused) as caught:
                sl.check_identity({"package": pkg, "version_code": 1})
            self.assertIn(words, str(caught.exception))
        with self.assertRaises(sl.Refused):
            sl.check_identity({"package": "io.unifiedtv.launcher", "version_code": None})

    def test_the_signed_name_is_the_one_the_app_looks_for(self):
        self.assertEqual("UnifiedTV-Launcher-0.5-preview-482113.apk",
                         sl.output_name({"version_name": "0.5-preview", "version_code": 482113}))
        self.assertEqual("UnifiedTV-Launcher-a_b_c-7.apk", sl.output_name({"version_name": "a/b c", "version_code": 7}))
        java = (ROOT / "preview" / "app" / "src" / "io" / "unifiedtv" / "preview" / "Updates.java").read_text(encoding="utf-8")
        self.assertIn('"UnifiedTV-Launcher-([0-9A-Za-z._-]{1,40})-([0-9]{1,10})\\\\.apk"', java,
                      "the app's update check matches this tool's names")


class BuildTools(unittest.TestCase):
    def test_pinned_downloads_are_googles_official_build_tools(self):
        for key in ("windows", "linux"):
            pinned = sl.BUILD_TOOLS[key]
            self.assertRegex(pinned["sha256"], r"^[0-9a-f]{64}$")
            self.assertRegex(pinned["sha1"], r"^[0-9a-f]{40}$")
            self.assertTrue(pinned["file"].startswith("build-tools_r35_"))
        self.assertEqual("https://dl.google.com/android/repository/", sl.BUILD_TOOLS_BASE)
        self.assertEqual("windows", sl.platform_key("win32"))
        self.assertEqual("linux", sl.platform_key("linux"))
        self.assertIsNone(sl.platform_key("darwin"))

    def test_a_download_that_doesnt_match_is_refused(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "bt.zip")
            data = b"official bytes"
            with open(path, "wb") as f:
                f.write(data)
            pinned = {"size": len(data), "sha1": hashlib.sha1(data).hexdigest(), "sha256": hashlib.sha256(data).hexdigest()}
            self.assertIsNone(sl.check_download(path, pinned))
            with self.assertRaises(sl.Refused):
                sl.check_download(path, dict(pinned, sha256="0" * 64))
            with self.assertRaises(sl.Refused):
                sl.check_download(path, dict(pinned, size=len(data) + 1))

    def test_only_the_needed_files_come_out_of_the_zip_and_never_outside(self):
        with tempfile.TemporaryDirectory() as d:
            z = os.path.join(d, "bt.zip")
            with zipfile.ZipFile(z, "w") as zf:
                zf.writestr("android-15/lib/apksigner.jar", b"jar")
                zf.writestr("android-15/zipalign.exe", b"exe")
                zf.writestr("android-15/aapt2.exe", b"not needed")
            dest = os.path.join(d, "cache")
            sl.extract_tools(z, dest)
            self.assertTrue(os.path.isfile(os.path.join(dest, "lib", "apksigner.jar")))
            self.assertTrue(os.path.isfile(os.path.join(dest, "zipalign.exe")))
            self.assertFalse(os.path.exists(os.path.join(dest, "aapt2.exe")))
            evil = os.path.join(d, "evil.zip")
            with zipfile.ZipFile(evil, "w") as zf:
                zf.writestr("android-15/../../zipalign", b"x")
            sl.extract_tools(evil, os.path.join(d, "cache2"))
            self.assertFalse(os.path.exists(os.path.join(d, "zipalign")), "a path leaving the folder is never written")

    def test_cached_tools_download_once_and_check_first(self):
        with tempfile.TemporaryDirectory() as d:
            calls = []

            def fake_download(url, to):
                calls.append(url)
                with open(to, "wb") as f:
                    f.write(b"tampered")
            if sl.platform_key() is None:
                self.skipTest("no pinned build-tools for this system")
            with contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaises(sl.Refused) as caught:
                    sl.cached_tools(os.path.join(d, "bt"), download=fake_download)
            self.assertIn("pinned", str(caught.exception))
            self.assertEqual([sl.BUILD_TOOLS_BASE + sl.BUILD_TOOLS[sl.platform_key()]["file"]], calls)
            self.assertFalse(os.path.exists(os.path.join(d, "bt", "lib", "apksigner.jar")), "nothing from a bad zip is kept")
            self.assertEqual([], [n for n in os.listdir(d) if n.endswith(".zip")], "the bad download is removed")


class NeverUninstalls(unittest.TestCase):
    def test_the_tool_never_uninstalls_or_clears(self):
        source = (TOOLS / "sign_launcher.py").read_text(encoding="utf-8")
        code = "\n".join(line for line in source.splitlines() if not line.lstrip().startswith("#"))
        for word in ("pm uninstall", "adb uninstall", "pm clear", "\"uninstall\"", "'uninstall'"):
            self.assertNotIn(word, code)
        self.assertNotIn("print(password", code)
        self.assertNotIn("argv.append(password", code)


if __name__ == "__main__":
    unittest.main()
