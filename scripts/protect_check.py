#!/usr/bin/env python3
"""On an emulator with Google Play: install each APK URL given on the command line
the way a person does (through the system installer, with app verification on)
and report what Play Protect says. Prints one line per APK."""
import re, subprocess, sys, time, urllib.request, os

def sh(*a, timeout=300):
    return subprocess.run(list(a), capture_output=True, text=True, timeout=timeout)

def adb(*a, **k): return sh("adb", *a, **k)

adb("shell", "settings", "put", "global", "package_verifier_enable", "1")
adb("shell", "settings", "put", "global", "verifier_verify_adb_installs", "1")
adb("shell", "settings", "put", "global", "package_verifier_user_consent", "1")
time.sleep(5)
verbose = False
failed = []
os.makedirs("apks", exist_ok=True)
for i, url in enumerate(sys.argv[1:]):
    path = f"apks/c{i}.apk"
    if url.startswith("http"):
        urllib.request.urlretrieve(url, path)
    else:
        import shutil; shutil.copy(url, path)
    badging = sh("aapt2", "dump", "badging", path).stdout
    pkg = re.search(r"package: name='([^']+)'", badging).group(1)
    adb("uninstall", pkg)
    adb("logcat", "-c")
    proc = subprocess.Popen(["adb", "install", path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    dialogs = []
    for _ in range(12):
        time.sleep(10)
        ui = adb("exec-out", "uiautomator", "dump", "/dev/tty").stdout
        texts = [t for t in re.findall(r'text="([^"]{2,})"', ui)]
        if any("Protect" in t or "harmful" in t.lower() for t in texts) and texts not in dialogs:
            dialogs.append(texts)
        if proc.poll() is not None:
            break
    if proc.poll() is None:
        proc.kill()
    class R: pass
    r = R(); r.stdout = (proc.stdout.read() if proc.stdout else ""); r.stderr = ""
    for d in dialogs:
        print(f"    dialog on screen: {d[:20]}")
    log = adb("logcat", "-d", "-v", "brief").stdout
    hits = [l for l in log.splitlines() if re.search(
        r"Finsky|PackageVerif|Verifier|PlayProtect|harmful|VerifyApps|Phonesky|potentially", l, re.I)]
    ui = adb("exec-out", "uiautomator", "dump", "/dev/tty").stdout
    shown = re.findall(r'text="([^"]{3,})"', ui)[:12]
    installed = pkg in adb("shell", "pm", "list", "packages", pkg).stdout
    print(f"=== {url.rsplit('/', 2)[-2]} {pkg}: adb={r.stdout.strip()[-120:]} {r.stderr.strip()[-200:]} installed={installed}")
    print(f"    screen: {shown}")
    for l in hits[-25:] if verbose else []:
        print("    " + l[:220])
    crashed = ""
    if installed:  # and it opens: nothing that stops on start is published
        adb("logcat", "-b", "all", "-c")
        adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1")
        time.sleep(10)
        crash = adb("logcat", "-d", "-b", "crash").stdout
        if f"Process: {pkg}" in crash or not adb("shell", "pidof", pkg).stdout.strip():
            crashed = crash[-1500:] or "closed by itself after opening"
            print(f"    does not stay open: {crashed}")
    verdict = "BLOCKED" if any("Harmful app blocked" in d or "harmful" in " ".join(d).lower() for d in dialogs) else "NOT INSTALLED" if not installed else "CRASHED" if crashed else "OK"
    print(f"RESULT {url.rsplit('/', 2)[-2] if url.startswith('http') else url}: {verdict}")
    if verdict != "OK":
        failed.append(url)
    for _ in range(3):
        ui = adb("exec-out", "uiautomator", "dump", "/dev/tty").stdout
        m = re.search(r'text="(Got it|OK|Cancel|Don.t install)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui)
        if not m:
            break
        x = (int(m.group(2)) + int(m.group(4))) // 2; y = (int(m.group(3)) + int(m.group(5))) // 2
        adb("shell", "input", "tap", str(x), str(y)); time.sleep(2)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    adb("uninstall", pkg)
sys.exit(1 if failed else 0)
