#!/usr/bin/env python3
"""Sign the Unified TV launcher with the owner's durable key, on the owner's own computer (docs/SIGNING.md, OD-08).

GitHub CI only test-signs. Its "UnifiedTV-Launcher-to-sign" artifact holds the household launcher (io.unifiedtv.launcher)
signed with a throwaway key; this tool re-signs that APK with the key make_preview_key.py made, so every later version
installs over the last one and keeps its settings. The key and its password never leave this computer.

What it does, in order, and it stops at the first thing that is wrong:
  1. reads the APK's own manifest and refuses anything that isn't io.unifiedtv.launcher (the preview and the
     .devicecheck review build are never signed with the household key);
  2. reads the certificate fingerprint make_preview_key.py recorded beside the key (or --fingerprint);
  3. finds apksigner and zipalign: an Android SDK's build-tools if there is one, otherwise Google's official
     build-tools 35.0.0 zip from dl.google.com, downloaded once into ~/UnifiedTV-tools and checked against the
     SHA-256 and size pinned below before anything in it is used;
  4. asks for the key's password: from the password file (UnifiedTV-signing-password/password.txt, or --password-file)
     or, when there is none, a hidden prompt. The password is never a command-line argument, is never printed or
     logged, and reaches apksigner only through its own environment;
  5. signs with apksigner (Java), then checks the result with `zipalign -c` and `apksigner verify`, and refuses it
     unless the one signer's SHA-256 is the recorded fingerprint;
  6. with --install, hands the signed APK to install_preview.py, which refuses a different key, a downgrade or a
     test-signed first install, and updates with `pm install -r`, so settings are kept. Nothing is ever uninstalled.

Usage (PowerShell or any shell):
    python sign_launcher.py APK [--out FOLDER] [--key-dir FOLDER] [--password-file FILE] [--fingerprint SHA256]
                                [--install] [--check-only]
        --out FOLDER         where the signed APK goes (default: beside APK)
        --key-dir FOLDER     the key folder (default: ~/UnifiedTV-signing)
        --password-file FILE a file holding only the password (default: the key folder's "-password" twin, if any)
        --fingerprint SHA256 the expected certificate SHA-256 (public), when the key folder doesn't record it
        --install            then install it on the TV with install_preview.py (set TV_HOST first)
        --check-only         with --install: install_preview.py --check (reads and compares only)

The signed file is named UnifiedTV-Launcher-<versionName>-<versionCode>.apk: the name the app's "Check for updates"
looks for in a GitHub release. Exit status: 0 signed (and installed, with --install), 1 refused or failed, 2 usage.
"""
import getpass
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
import install_preview  # noqa: E402  (manifest reading, shared with the safe installer)
import make_preview_key  # noqa: E402  (key names and where Java lives)

LAUNCHER = "io.unifiedtv.launcher"
ALIAS = make_preview_key.ALIAS
KEYSTORE = make_preview_key.KEYSTORE
PASSWORD_ENV = "UNIFIEDTV_SIGN_PASS"
OUTPUT_NAME = "UnifiedTV-Launcher-{name}-{code}.apk"

# Google's official Android SDK build-tools 35.0.0, as listed in https://dl.google.com/android/repository/repository2-3.xml
# (which gives size and SHA-1). The SHA-256 values were computed from the downloaded files on 29 November 2026, after
# their size and SHA-1 matched that list. Only these two files are ever downloaded, and only from this host.
BUILD_TOOLS_VERSION = "35.0.0"
BUILD_TOOLS_BASE = "https://dl.google.com/android/repository/"
BUILD_TOOLS = {
    "windows": {"file": "build-tools_r35_windows.zip", "size": 59878107,
                "sha1": "af059bb67cf7786f45ee0db85e2d24985df1b4b6",
                "sha256": "5753c679a1b90bcf6fbc9945a2ce39dfb9e74f1df0831a1e1866ae5b594326f0"},
    "linux": {"file": "build-tools_r35_linux.zip", "size": 61958799,
              "sha1": "2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc",
              "sha256": "bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88"},
}
# The only files taken out of the zip (its top folder, "android-15/", is dropped).
BUILD_TOOLS_FILES = ("lib/apksigner.jar", "zipalign", "zipalign.exe", "libwinpthread-1.dll",
                     "lib64/libc++.so", "lib64/libc++.so.1")

USAGE_FLAGS = ("--out", "--key-dir", "--password-file", "--fingerprint")
SWITCHES = ("--install", "--check-only")


class Refused(Exception):
    """A plain-words reason to stop. Never carries the password."""


# --- pure parts (tests/test_sign_launcher.py; no Java, no network, no TV)

def parse_args(argv):
    """The options as a dict, or Refused with what was wrong. A password can never be given as an argument."""
    opts = {"apk": None, "out": None, "key_dir": os.path.expanduser("~/UnifiedTV-signing"), "password_file": None,
            "fingerprint": None, "install": False, "check_only": False}
    args = list(argv)
    while args:
        a = args.pop(0)
        flag = a.split("=", 1)[0]
        if re.search(r"pass(word)?$|pwd$|secret|storepass|keypass", flag.lstrip("-"), re.I) and flag != "--password-file":
            raise Refused("A password is never given on the command line (other programs and the shell's history could "
                          "read it). Leave it in the password file, or type it when asked.")
        if flag in USAGE_FLAGS:
            if "=" in a:
                value = a.split("=", 1)[1]
            elif args:
                value = args.pop(0)
            else:
                raise Refused(f"{flag} needs a value.")
            opts[flag[2:].replace("-", "_")] = value
        elif a in SWITCHES:
            opts[a[2:].replace("-", "_")] = True
        elif a.startswith("-"):
            raise Refused(f"Unknown option {a}.")
        elif opts["apk"] is None:
            opts["apk"] = a
        else:
            raise Refused("Give one APK only.")
    if opts["apk"] is None:
        raise Refused("Which APK? Give the path to UnifiedTV-Launcher.apk from the UnifiedTV-Launcher-to-sign download.")
    if opts["check_only"] and not opts["install"]:
        raise Refused("--check-only goes with --install.")
    if opts["fingerprint"] is not None and not normalise_fingerprint(opts["fingerprint"]):
        raise Refused("--fingerprint must be a SHA-256: 64 hexadecimal characters, with or without colons.")
    for key in ("out", "key_dir", "password_file"):
        if opts[key]:
            opts[key] = os.path.expanduser(opts[key])
    return opts


def normalise_fingerprint(text):
    """A SHA-256 fingerprint as 64 lower-case hex characters ('' when it isn't one). keytool prints AB:CD:..., apksigner
    prints abcd...: both compare equal here."""
    if not text:
        return ""
    s = re.sub(r"[\s:]", "", text.strip()).lower()
    return s if re.fullmatch(r"[0-9a-f]{64}", s) else ""


def recorded_fingerprint(texts):
    """The certificate SHA-256 make_preview_key.py wrote into README.txt or local-build.txt, or ''."""
    for text in texts:
        for line in (text or "").splitlines():
            m = re.match(r"\s*Certificate SHA-256[^:]*:\s*([0-9A-Fa-f:\s]+)$", line)
            if m and normalise_fingerprint(m.group(1)):
                return normalise_fingerprint(m.group(1))
    return ""


def check_identity(ident):
    """None when the manifest is the household launcher, otherwise Refused."""
    pkg = (ident or {}).get("package") or ""
    if pkg != LAUNCHER:
        if pkg.endswith(".devicecheck"):
            why = "it is a review build, which always stays test-signed so it can be removed without touching anything"
        elif pkg == "io.unifiedtv.preview":
            why = "the preview is never signed with the household key (docs/SIGNING.md)"
        else:
            why = "only the Unified TV launcher is signed with this key"
        raise Refused(f"Refused: this APK is {pkg or 'not readable as an Android app'}, not {LAUNCHER}: {why}. "
                      "Use UnifiedTV-Launcher.apk from the UnifiedTV-Launcher-to-sign download.")
    if ident.get("version_code") is None:
        raise Refused("Refused: the APK's versionCode couldn't be read.")


def output_name(ident):
    """UnifiedTV-Launcher-<versionName>-<versionCode>.apk, the name the app's update check looks for."""
    name = re.sub(r"[^0-9A-Za-z._-]", "_", ident.get("version_name") or "") or "unnamed"
    return OUTPUT_NAME.format(name=name[:40], code=int(ident["version_code"]))


def signer_digests(apksigner_output):
    """Every signer's certificate SHA-256 from `apksigner verify --print-certs`, lower-case hex."""
    return [normalise_fingerprint(m) for m in
            re.findall(r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F:]+)", apksigner_output)]


def check_signer(apksigner_output, expected):
    """None when exactly one signer and it is the expected key; otherwise Refused."""
    found = signer_digests(apksigner_output)
    if len(found) != 1:
        raise Refused(f"Refused: the signed APK has {len(found)} signers; it must have exactly one, the household key.")
    if found[0] != normalise_fingerprint(expected):
        raise Refused("Refused: the signed APK's certificate is not the one recorded when the key was made "
                      f"(expected {expected[:16]}..., found {found[0][:16]}...). Is this the right key folder?")


def scrub(text, password):
    """Text with the password, if it somehow appears, replaced: nothing this tool prints can show it."""
    text = text or ""
    return text.replace(password, "[hidden]") if password else text


def first_lines(text, n=3):
    """A tool's first few lines of output (not a Java stack trace)."""
    lines = [line for line in (text or "").strip().splitlines() if line.strip() and not line.lstrip().startswith("at ")]
    return "\n".join(lines[:n])


def sign_command(java, jar, keystore, unsigned, signed):
    """apksigner's sign command. The password goes by name (env:VAR), never by value."""
    return [java, "-jar", jar, "sign", "--ks", keystore, "--ks-type", "PKCS12", "--ks-key-alias", ALIAS,
            "--ks-pass", f"env:{PASSWORD_ENV}", "--key-pass", f"env:{PASSWORD_ENV}",
            "--v4-signing-enabled", "false", "--out", signed, unsigned]


def platform_key(system=None):
    """'windows' or 'linux' for the pinned build-tools zip, or None (macOS: install Android Studio's SDK)."""
    system = system or sys.platform
    if system.startswith("win"):
        return "windows"
    if system.startswith("linux"):
        return "linux"
    return None


def check_download(path, pinned):
    """None when the file has the pinned size, SHA-1 and SHA-256; otherwise Refused."""
    size = os.path.getsize(path)
    if size != pinned["size"]:
        raise Refused(f"Refused: the downloaded build-tools are {size} bytes, not the {pinned['size']} pinned. Nothing in them was used.")
    sha1, sha256 = hashlib.sha1(), hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            sha1.update(block)
            sha256.update(block)
    if sha256.hexdigest() != pinned["sha256"] or sha1.hexdigest() != pinned["sha1"]:
        raise Refused("Refused: the downloaded build-tools don't match the pinned SHA-256. Nothing in them was used.")


def extract_tools(zip_path, dest):
    """Only BUILD_TOOLS_FILES from the build-tools zip into dest; never a path outside it."""
    os.makedirs(dest, exist_ok=True)
    root = os.path.realpath(dest)
    with zipfile.ZipFile(zip_path) as zf:
        for info in zf.infolist():
            parts = info.filename.replace("\\", "/").split("/", 1)
            if len(parts) != 2 or parts[1] not in BUILD_TOOLS_FILES:
                continue
            target = os.path.realpath(os.path.join(root, *parts[1].split("/")))
            if not target.startswith(root + os.sep):
                raise Refused(f"Refused: {info.filename} would land outside {dest}.")
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with zf.open(info) as src, open(target, "wb") as out:
                shutil.copyfileobj(src, out)
            if not target.endswith((".jar", ".dll")):
                os.chmod(target, 0o755)


# --- the computer: files, tools and Java

def read_text(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except OSError:
        return ""


def expected_fingerprint(opts):
    if opts["fingerprint"]:
        return normalise_fingerprint(opts["fingerprint"])
    folder = opts["key_dir"]
    found = recorded_fingerprint([read_text(os.path.join(folder, "README.txt")),
                                  read_text(os.path.join(make_preview_key.password_folder(folder), "local-build.txt"))])
    if not found:
        raise Refused(f"Refused: no certificate fingerprint is recorded in {folder}\\README.txt. Give it with "
                      "--fingerprint (it is public: the SHA-256 make_preview_key.py printed, also in your password manager).")
    return found


def password_path(opts):
    """The password file to read, or None to ask with a hidden prompt."""
    if opts["password_file"]:
        if not os.path.isfile(opts["password_file"]):
            raise Refused(f"Refused: there is no password file at {opts['password_file']}.")
        return opts["password_file"]
    default = os.path.join(make_preview_key.password_folder(opts["key_dir"]), "password.txt")
    return default if os.path.isfile(default) else None


def read_password(path, prompt=getpass.getpass):
    """The password from the file's first line, or typed at a hidden prompt (nothing is echoed or printed)."""
    if path:
        password = read_text(path).splitlines()[0].strip() if read_text(path).strip() else ""
    else:
        password = prompt("Password for the Unified TV signing key (it isn't shown as you type): ").strip()
    if not password:
        raise Refused("No password was given, so nothing was signed.")
    return password


def sdk_tools():
    """(apksigner.jar, zipalign) from an installed Android SDK's newest build-tools, or None."""
    homes = [os.environ.get("ANDROID_HOME", ""), os.environ.get("ANDROID_SDK_ROOT", "")]
    if os.name == "nt":
        homes.append(os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk"))
    else:
        homes += [os.path.expanduser("~/Android/Sdk"), os.path.expanduser("~/Library/Android/sdk"), os.path.expanduser("~/android-sdk")]
    exe = "zipalign.exe" if os.name == "nt" else "zipalign"
    for home in homes:
        if not home or not os.path.isdir(os.path.join(home, "build-tools")):
            continue
        for version in sorted(os.listdir(os.path.join(home, "build-tools")), reverse=True):
            folder = os.path.join(home, "build-tools", version)
            jar, align = os.path.join(folder, "lib", "apksigner.jar"), os.path.join(folder, exe)
            if os.path.isfile(jar) and os.path.isfile(align):
                return jar, align
    return None


def cached_tools(cache=None, download=urllib.request.urlretrieve):
    """(apksigner.jar, zipalign) from the checked build-tools in ~/UnifiedTV-tools, downloading them once if needed."""
    key = platform_key()
    if key is None:
        raise Refused("No Android SDK was found. On this kind of computer, install Android Studio (it brings the SDK), then run this again.")
    pinned = BUILD_TOOLS[key]
    cache = cache or os.path.join(os.path.expanduser("~"), "UnifiedTV-tools", "build-tools-" + BUILD_TOOLS_VERSION)
    jar = os.path.join(cache, "lib", "apksigner.jar")
    align = os.path.join(cache, "zipalign.exe" if key == "windows" else "zipalign")
    if os.path.isfile(jar) and os.path.isfile(align):
        return jar, align
    os.makedirs(os.path.dirname(cache), exist_ok=True)
    url = BUILD_TOOLS_BASE + pinned["file"]
    print(f"No Android SDK found: downloading Google's build-tools {BUILD_TOOLS_VERSION} once ({pinned['size'] // 1048576} MB) from dl.google.com.")
    fd, tmp = tempfile.mkstemp(prefix="build-tools-", suffix=".zip", dir=os.path.dirname(cache))
    os.close(fd)
    try:
        download(url, tmp)
        check_download(tmp, pinned)
        extract_tools(tmp, cache)
    finally:
        try:
            os.remove(tmp)
        except OSError:
            pass
    if not (os.path.isfile(jar) and os.path.isfile(align)):
        raise Refused("Refused: the build-tools zip didn't hold apksigner and zipalign.")
    print("Build-tools checked against the pinned SHA-256 and kept in", cache)
    return jar, align


def java_path():
    """java beside keytool (PATH, JAVA_HOME or Android Studio's bundled Java), or None."""
    found = shutil.which("java")
    if found:
        return found
    tool = make_preview_key.keytool()
    if tool:
        java = os.path.join(os.path.dirname(tool), "java.exe" if os.name == "nt" else "java")
        if os.path.isfile(java):
            return java
    return None


def run(cmd, password, env=None):
    """Runs a tool; its output is returned with the password scrubbed, never printed raw."""
    r = subprocess.run(cmd, capture_output=True, text=True, env=env)
    return r.returncode, scrub(r.stdout, password), scrub(r.stderr, password)


def sign(opts, password, tools, java, expected):
    """Signs the APK into opts['out']; returns the signed path. Removes a half-made or wrong file."""
    jar, align = tools
    ident = install_preview.apk_identity(opts["apk"])
    check_identity(ident)
    out_dir = opts["out"] or os.path.dirname(os.path.abspath(opts["apk"]))
    os.makedirs(out_dir, exist_ok=True)
    signed = os.path.join(out_dir, output_name(ident))
    if os.path.abspath(signed) == os.path.abspath(opts["apk"]):
        raise Refused("Refused: the signed APK would replace its own input. Give --out another folder.")
    keystore = os.path.join(opts["key_dir"], KEYSTORE)
    if not os.path.isfile(keystore):
        raise Refused(f"Refused: no signing key at {keystore}. Restore the key folder from your USB backup first.")
    env = dict(os.environ)
    env[PASSWORD_ENV] = password
    temp = signed + ".partial"
    try:
        code, out, err = run(sign_command(java, jar, keystore, opts["apk"], temp), password, env)
        if code != 0:
            if re.search(r"password|keystore|Failed to load signer", err, re.I):
                raise Refused("Refused: the password didn't open the key. Nothing was signed. Check it in your password manager.")
            raise Refused(f"Refused: apksigner failed. Nothing was signed.\n{first_lines(err)}")
        env.pop(PASSWORD_ENV, None)
        code, out, err = run([align, "-c", "-p", "4", temp], password)
        if code != 0:
            raise Refused(f"Refused: zipalign says the signed APK isn't aligned.\n{first_lines(out + err)}")
        code, out, err = run([java, "-jar", jar, "verify", "--print-certs", "--verbose", temp], password)
        if code != 0:
            raise Refused(f"Refused: apksigner couldn't verify the signed APK.\n{first_lines(err)}")
        check_signer(out, expected)
        if install_preview.apk_identity(temp)["package"] != LAUNCHER:
            raise Refused("Refused: the signed APK is no longer the launcher.")
        os.replace(temp, signed)
    finally:
        env.pop(PASSWORD_ENV, None)
        if os.path.exists(temp):
            os.remove(temp)
    sha = install_preview.sha256_file(signed)
    with open(os.path.join(out_dir, "SIGNING.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("Signing: durable Unified TV launcher key (" + os.path.basename(signed) + ").\n"
                "Launcher updates install over earlier launchers signed with this same certificate, keeping settings.\n"
                f"Launcher certificate SHA-256: {expected}\n"
                f"APK SHA-256: {sha}\n")
    print(f"Signed: {signed}")
    print(f"  package {ident['package']}, version {ident['version_name']} ({ident['version_code']})")
    print(f"  certificate SHA-256 {expected} (matches the one recorded with the key)")
    print(f"  APK SHA-256 {sha}")
    return signed


def main(argv):
    try:
        opts = parse_args(argv)
    except Refused as why:
        print(why)
        print(__doc__)
        return 2
    password = ""
    try:
        if not os.path.isfile(opts["apk"]):
            raise Refused(f"There is no file at {opts['apk']}.")
        check_identity(install_preview.apk_identity(opts["apk"]))
        expected = expected_fingerprint(opts)
        java = java_path()
        if not java:
            raise Refused("Java wasn't found. Install a Java JDK 17 (docs/SIGNING.md shows how), then run this again.")
        tools = sdk_tools() or cached_tools()
        password = read_password(password_path(opts))
        signed = sign(opts, password, tools, java, expected)
        password = ""
        if not opts["install"]:
            print("Next: python " + os.path.join("preview", "tools", "install_preview.py") + " " + signed + "   (or run this again with --install)")
            return 0
        cmd = [sys.executable, os.path.join(HERE, "install_preview.py"), signed] + (["--check"] if opts["check_only"] else [])
        return subprocess.run(cmd).returncode
    except Refused as why:
        print(scrub(str(why), password))
        return 1
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        print(scrub(f"Stopped: {error}", password))
        return 1
    finally:
        password = ""


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
