#!/usr/bin/env python3
"""On a running emulator: takes the pictures shown on an app's page in the store.

Installs the version the store lists, fills it with made-up samples (no real names, numbers or
files), opens the screens below in Arabic and in English, and prints each picture to the log as
"PICTURE <package> <language> <number> <base64 webp>". Nothing is published: a picture is looked at
first, then saved by hand as repo/pictures/<package>-<language>-<number>.webp.

ONLY=<package>[,<package>] takes only those. Every app has two pictures in each language.
XQ55 Browser does not allow screenshots on a phone, and that stays so: its pictures are of the
emulator's own window, taken from outside Android. XQ55 File Manager and XQ55 System Info have no
published file yet; their pictures come from the screen tests in their own repositories."""
import base64
import datetime
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TMP = tempfile.mkdtemp()
WIDTH = 540


def adb(*a, timeout=180):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, errors="replace", timeout=timeout)
    return (r.stdout + r.stderr).strip()


def sh(command):
    return adb("shell", command)


def screen():
    """[(text, x, y)] of what is on the screen."""
    ui = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    found = []
    for node in re.findall(r"<node [^>]*>", ui):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        for key in ("text", "content-desc"):
            t = re.search(rf' {key}="([^"]+)"', node)
            if t and b:
                x1, y1, x2, y2 = map(int, b.groups())
                found.append((t.group(1), (x1 + x2) // 2, (y1 + y2) // 2))
    return found


def tap(*names, highest=False):
    """Taps the first thing on the screen called one of [names], or the highest; False when there is none."""
    for text, x, y in sorted(screen(), key=lambda t: t[2]) if highest else screen():
        if text in names:
            sh(f"input tap {x} {y}")
            time.sleep(3)
            return True
    print("  nothing called", names, flush=True)
    return False


def tidy_bar():
    """A quiet status bar: ten o'clock, full battery, no notifications."""
    sh("settings put global sysui_demo_allowed 1")
    for extra in ("enter", "clock -e hhmm 1000", "notifications -e visible false", "battery -e level 100 -e plugged false",
                  "network -e wifi show -e level 4 -e fully true", "network -e mobile hide"):
        sh(f"am broadcast -a com.android.systemui.demo -e command {extra}")
    time.sleep(1)


def outside():
    """A picture of the emulator's window, taken by the emulator and not by Android."""
    folder = tempfile.mkdtemp()
    print(adb("emu", "screenrecord", "screenshot", folder), flush=True)
    for _ in range(20):
        for name in os.listdir(folder):
            data = open(os.path.join(folder, name), "rb").read()
            if data.endswith(b"IEND\xaeB`\x82"):
                return data
        time.sleep(1)
    raise RuntimeError("the emulator took no picture")


def picture(pkg, lang, n, take=None):
    tidy_bar()
    png = take() if take else subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    im = Image.open(io.BytesIO(png)).convert("RGB")
    im = im.resize((WIDTH, round(im.height * WIDTH / im.width)), Image.LANCZOS)
    out = io.BytesIO()
    im.save(out, "WEBP", quality=80, method=6)
    print(f"{pkg} {lang} {n}:", [t for t, _, _ in screen()][:25], flush=True)
    print("PICTURE", pkg, lang, n, base64.b64encode(out.getvalue()).decode(), flush=True)


def launch(pkg):
    sh(f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1")
    time.sleep(6)


def click(pkg, lang):
    text = "رقمي 50000000" if lang == "ar" else "My number is 50000000"
    sh("input keyevent KEYCODE_HOME")
    sh(f"am start -a android.intent.action.PROCESS_TEXT -t text/plain --es android.intent.extra.PROCESS_TEXT '{text}' -n {pkg}/.MainActivity")
    time.sleep(5)
    picture(pkg, lang, 1)
    sh(f"am start -a android.intent.action.APPLICATION_PREFERENCES -p {pkg}")
    time.sleep(4)
    picture(pkg, lang, 2)


def sample_pdf(path, title, pages):
    ims = []
    for p in range(1, pages + 1):
        im = Image.new("RGB", (1240, 1754), "white")
        d = ImageDraw.Draw(im)
        d.text((110, 120), title, fill="black", font_size=64)
        d.text((1080, 1640), str(p), fill="black", font_size=36)
        for row in range(26):
            d.rectangle((110, 280 + row * 50, 1130 - (row * 97) % 260, 296 + row * 50), fill=(205, 205, 205))
        ims.append(im)
    ims[0].save(path, "PDF", save_all=True, append_images=ims[1:], resolution=150)


def docs(pkg, lang):
    names = {
        "ar": ["دليل المستخدم.pdf", "خطة الأسبوع.docx", "ميزانية تجريبية.xlsx", "عرض المشروع.pptx", "قائمة المهام.txt", "نموذج فارغ.pdf"],
        "en": ["User guide.pdf", "Week plan.docx", "Sample budget.xlsx", "Project slides.pptx", "To do.txt", "Empty form.pdf"],
    }[lang]
    sh("rm -rf /sdcard/Documents/* /sdcard/Download/*")
    for name in names:
        path = os.path.join(TMP, name)
        if name.endswith(".pdf"):
            sample_pdf(path, "XQ55 sample document", 4)
        elif name.endswith(".txt"):
            open(path, "w").write("XQ55\n" * 200)
        else:
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("sample.bin", os.urandom(40_000))
        adb("push", path, f"/sdcard/Documents/{name}")
    sh(f"appops set {pkg} MANAGE_EXTERNAL_STORAGE allow")
    launch(pkg)
    picture(pkg, lang, 1)
    tap(names[0], names[0][:-4])
    time.sleep(3)
    picture(pkg, lang, 2)


def guard(pkg, lang):
    launch(pkg)
    for state in (f"{pkg}/.system.GuardA11yService", "''"):  # it starts surely only the second time
        sh(f"settings put secure enabled_accessibility_services {state}; settings put secure accessibility_enabled 1")
        time.sleep(4)
    sh(f"settings put secure enabled_accessibility_services {pkg}/.system.GuardA11yService; settings put secure accessibility_enabled 1")
    time.sleep(8)
    launch(pkg)
    picture(pkg, lang, 1)
    # Reading the screen for the log stops the accessibility service: start it again.
    sh("settings put secure enabled_accessibility_services ''")
    sh(f"settings put secure enabled_accessibility_services {pkg}/.system.GuardA11yService")
    launch(pkg)
    sh("input swipe 540 1900 540 700 600")
    time.sleep(3)
    picture(pkg, lang, 2)


def calendar(pkg, lang):
    own = "caller_is_syncadapter=true&account_name=XQ55&account_type=com.google"
    sh(f"content delete --uri 'content://com.android.calendar/calendars?{own}'")
    sh(f"content insert --uri 'content://com.android.calendar/calendars?{own}' --bind account_name:s:XQ55 "
       "--bind account_type:s:com.google --bind name:s:XQ55 --bind calendar_displayName:s:XQ55 --bind calendar_color:i:-3890880 "
       "--bind calendar_access_level:i:700 --bind ownerAccount:s:XQ55 --bind visible:i:1 --bind sync_events:i:1")
    row = re.search(r"_id=(\d+)", sh("content query --uri content://com.android.calendar/calendars --projection _id --where \"account_name='XQ55'\""))
    today = datetime.datetime.now(datetime.timezone.utc).replace(hour=9, minute=0, second=0, microsecond=0)
    events = {"ar": ["اجتماع", "موعد الأسنان", "تسليم المشروع", "رحلة", "رياضة"],
              "en": ["Meeting", "Dentist", "Project due", "Trip", "Workout"]}[lang]
    for i, (title, day) in enumerate(zip(events, (0, 2, 5, -4, -8))):
        start = int((today + datetime.timedelta(days=day, hours=i)).timestamp() * 1000)
        print(sh(f"content insert --uri content://com.android.calendar/events --bind calendar_id:i:{row.group(1)} --bind 'title:s:{title}' "
                 f"--bind dtstart:l:{start} --bind dtend:l:{start + 3600000} --bind eventTimezone:s:UTC"))
    print(sh("content query --uri content://com.android.calendar/events --projection _id:calendar_id:title:dtstart:visible"))
    launch(pkg)
    picture(pkg, lang, 1)
    adb("root")
    time.sleep(3)
    sh(f"am force-stop {pkg}")
    print(sh(f"am start -n {pkg}/.ui.EventEditActivity"), flush=True)
    time.sleep(6)
    picture(pkg, lang, 2)


def keyboard(pkg, lang):
    ime = f"{pkg}/.XQ55ImeService"
    adb("root")
    time.sleep(3)
    prefs = f"/data/data/{pkg}/shared_prefs/{pkg}_preferences.xml"
    sh(f"am force-stop {pkg}")
    sh(f"""sed -i 's#</map>#<boolean name="last_arabic" value="{str(lang == 'ar').lower()}" /></map>#' {prefs}""")
    launch(pkg)
    for _ in range(12):  # right after an install Android does not know the keyboard yet, or forgets it
        print(sh(f"ime enable {ime}"), sh(f"ime set {ime}"), flush=True)
        time.sleep(5)
        if sh("settings get secure default_input_method") == ime and sh("dumpsys input_method | grep mCurId=").find(ime) >= 0:
            break
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    launch(pkg)
    picture(pkg, lang, 2)
    fields = re.findall(r'<node [^>]*class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',
                        adb("exec-out", "uiautomator", "dump", "/dev/tty"))
    print("fields", fields, flush=True)
    x1, y1, x2, y2 = map(int, fields[0])
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    time.sleep(5)
    picture(pkg, lang, 1)


def browser(pkg, lang):
    launch(pkg)
    picture(pkg, lang, 1, outside)
    sh(f"am start -a android.intent.action.VIEW -d https://xq55.com/ -p {pkg}")
    time.sleep(20)
    tap("القائمة", "Menu", highest=True)  # the browser's own, above the page and its menu
    picture(pkg, lang, 2, outside)
    if not tap("الإعدادات", "Settings"):
        raise RuntimeError("the settings did not open")
    time.sleep(3)
    picture(pkg, lang, 3, outside)


def launcher(pkg, lang):
    adb("root")
    time.sleep(3)
    sh("pm disable-user --user 0 com.android.stk")
    launch(pkg)
    sh(f"am force-stop {pkg}")
    prefs = f"/data/data/{pkg}/shared_prefs/xq55home.xml"
    print(sh(f"""grep -q 'name="lang"' {prefs} || sed -i 's#</map>#<string name="lang">{lang}</string></map>#' {prefs}; grep lang {prefs}"""))
    sh(f"cmd notification allow_listener {pkg}/{pkg}.BadgeService")
    sh(f"am start -a android.intent.action.MAIN -c android.intent.category.HOME -p {pkg}")
    time.sleep(8)
    picture(pkg, lang, 1)
    launch(pkg)
    picture(pkg, lang, 2)
    sh(f"am start -a android.intent.action.MAIN -c android.intent.category.HOME -p {pkg}")
    time.sleep(4)
    # Several apps chosen together: hold one, Select, then touch two more.
    x, y = next((x, y) for text, x, y in screen() if text == "Drive")
    sh(f"input swipe {x} {y} {x} {y} 1200")
    time.sleep(3)
    print("  held:", [t for t, _, _ in screen()][:25], flush=True)
    if not (tap("تحديد", "Select") and tap("Maps") and tap("YouTube")):
        raise RuntimeError("several apps could not be chosen")
    picture(pkg, lang, 3)


def website(pkg, lang):
    launch(pkg)
    time.sleep(12)
    picture(pkg, lang, 1)
    sh("input tap 540 900")
    time.sleep(12)
    picture(pkg, lang, 2)


def mybox(pkg, lang):
    adb("root")
    time.sleep(3)
    launch(pkg)
    time.sleep(6)
    picture(pkg, lang, 1)
    tap("XQ55 Docs")
    picture(pkg, lang, 2)


SCREENS = {f"com.xq55.{f.__name__}": f for f in (click, docs, guard, calendar, launcher, website, mybox, keyboard, browser)}

with open(os.path.join(ROOT, "repo", "apps.json"), encoding="utf-8") as f:
    INDEX = {a["packageName"]: a for a in json.load(f)["apps"]}
only = [p for p in os.environ.get("ONLY", "").split(",") if p] or list(SCREENS)
print(sh("wm size"), sh("wm density"))
# A slow start makes Android say that its own launcher does not respond, over every picture.
sh("settings put global hide_error_dialogs 1")
time.sleep(30)
if any("isn't responding" in t for t, _, _ in screen()):
    tap("Wait")
failed = False
for pkg in only:
    apk = os.path.join(TMP, "app.apk")
    urllib.request.urlretrieve(INDEX[pkg]["apkUrl"], apk)
    for lang in ("ar", "en"):
        adb("uninstall", pkg)
        print(pkg, INDEX[pkg]["versionName"], adb("install", "-g", apk)[-40:], flush=True)
        # A language chosen before the first start can be lost: some apps write their own then.
        launch(pkg)
        sh(f"am force-stop {pkg}")
        sh(f"cmd locale set-app-locales {pkg} --user 0 --locales {lang}")
        print(sh(f"cmd locale get-app-locales {pkg} --user 0"), flush=True)
        try:
            SCREENS[pkg](pkg, lang)
        except Exception as e:
            failed = True
            print(f"{pkg} {lang} FAILED: {type(e).__name__}: {e}", flush=True)
    adb("uninstall", pkg)
sys.exit(failed)
