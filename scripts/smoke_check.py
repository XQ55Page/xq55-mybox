#!/usr/bin/env python3
"""On a running emulator: open every APK that is waiting to be published, before anyone gets it.

Reads <dir>/pending.json (written by sync_apps.py). Each app is installed over the version the
store lists now, as an update reaches a phone, then opened in Arabic and in English. Writes
<dir>/results.json: tag -> {"result": "ok" | "crash", "why": ...}, and shots/<package>-<language>.png.
An app the emulator could not check gets no result, so it is not published and is tried again later.
SMOKE_CRASH=1 crashes each app on purpose, to test that the check notices."""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIR = sys.argv[1]
SHOTS = os.path.join(ROOT, "shots")
WAIT = 8


def adb(*a, timeout=180):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, errors="replace", timeout=timeout)
    return (r.stdout + r.stderr).strip()


def phone_is_up():
    return adb("shell", "getprop", "sys.boot_completed") == "1"


def crash_of(pkg):
    """What stopped [pkg], from the crash log and the "isn't responding" records; "" when nothing did."""
    log = adb("logcat", "-d", "-b", "crash")
    if re.search(rf"Process: {re.escape(pkg)}\b|>>> {re.escape(pkg)}", log):
        return log[-1500:]
    anr = re.search(rf"ANR in {re.escape(pkg)}\b.*", adb("logcat", "-d", "-b", "system"))
    return anr.group(0) if anr else ""


# Apps whose language is only their own setting: package -> its settings file and key.
OWN_LANGUAGE = {"com.xq55.launcher": ("xq55home.xml", "lang")}


def choose_language(pkg, lang):
    adb("shell", "cmd", "locale", "set-app-locales", pkg, "--user", "0", "--locales", lang)
    if pkg in OWN_LANGUAGE:
        file, key = OWN_LANGUAGE[pkg]
        path = f"/data/data/{pkg}/shared_prefs/{file}"
        adb("root")
        adb("wait-for-device")
        adb("shell", f"""sed -i -e '/name="{key}"/d' -e 's#</map>#<string name="{key}">{lang}</string>\\n</map>#' {path}""")
        print(f"{pkg} language set:", adb("shell", f"""grep 'name="{key}"' {path}"""), flush=True)


def check(app):
    pkg, apk = app["package"], os.path.join(DIR, app["file"])
    adb("uninstall", pkg)
    old = next((a for a in INDEX if a["packageName"] == pkg and a.get("assetId")), None)
    if old and old["versionCode"] < app["versionCode"]:
        path = os.path.join(DIR, "old.apk")
        urllib.request.urlretrieve(old["apkUrl"], path)
        adb("install", "-g", path)
        os.remove(path)
    out = adb("install", "-r", "-g", apk)
    if "Success" not in out:
        if not phone_is_up() or not re.search(r"INSTALL_|Failure", out):
            raise RuntimeError(f"emulator: {out[-300:]}")
        return "crash", f"does not install: {out[-300:]}"
    # Apps that keep their own language write it on the first start, over one chosen before it.
    adb("logcat", "-b", "all", "-c")
    adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(WAIT)
    if why := crash_of(pkg):
        if not phone_is_up():
            raise RuntimeError("emulator went away")
        return "crash", f"first start: {why}"
    for lang in ("ar", "en"):
        adb("shell", "am", "force-stop", pkg)
        choose_language(pkg, lang)
        adb("logcat", "-b", "all", "-c")
        if "No activities found" in adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"):
            return "ok", "installs; it has no icon to open"
        time.sleep(WAIT)
        if os.environ.get("SMOKE_CRASH"):
            adb("shell", "am", "crash", pkg)
            time.sleep(3)
        # A launcher's icon opens its settings: open its home screen as well.
        if "Starting" in (home := adb("shell", "am", "start", "-a", "android.intent.action.MAIN", "-c",
                                      "android.intent.category.HOME", "-p", pkg)) and "Error" not in home:
            time.sleep(WAIT)
        why = crash_of(pkg)
        if not why and not adb("shell", "pidof", pkg):
            why = "closed by itself after opening"
            log = adb("logcat", "-d", "-v", "time", "-b", "events,system,main").splitlines()
            print("\n".join([l[:300] for l in log if pkg in l or "am_kill" in l or "lowmemorykiller" in l][-60:]), flush=True)
        with open(os.path.join(SHOTS, f"{pkg}-{lang}.png"), "wb") as f:
            f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
        ui = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        print(f"{pkg} [{lang}] screen:", [t for t in re.findall(r'text="([^"]{2,})"', ui)][:12], flush=True)
        if why:
            if not phone_is_up():
                raise RuntimeError("emulator went away")
            return "crash", f"opened in {lang}: {why}"
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
    return "ok", "opens in Arabic and English"


with open(os.path.join(ROOT, "repo", "apps.json"), encoding="utf-8") as f:
    INDEX = json.load(f)["apps"]
os.makedirs(SHOTS, exist_ok=True)
with open(os.path.join(DIR, "pending.json"), encoding="utf-8") as f:
    pending = json.load(f)
results = {}
for app in pending:
    for attempt in (1, 2):  # a real crash happens twice; a slow emulator rarely does
        try:
            result, why = check(app)
        except Exception as e:  # the emulator's fault, not the app's
            print(f"{app['tag']}: not checked: {e}", flush=True)
            continue
        results[app["tag"]] = {"result": result, "why": why}
        print(f"{app['tag']}: {result}, attempt {attempt}: {why}", flush=True)
        if result == "ok":
            break
    adb("uninstall", app["package"])
with open(os.path.join(DIR, "results.json"), "w", encoding="utf-8") as f:
    json.dump(results, f, ensure_ascii=False, indent=2)
