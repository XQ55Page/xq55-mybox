import base64, html, io, re, subprocess, time, urllib.request
from PIL import Image
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=120); return r.stdout + r.stderr
def sh(c): return adb("shell", c)
def ui():
    sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml"); return sh("cat /sdcard/ui.xml")
def nodes(x):
    for m in re.finditer(r"<node [^>]*>", x):
        g = lambda k: html.unescape((re.search(rf' {k}="([^"]*)"', m[0]) or [0, ""])[1])
        yield g("text"), g("content-desc"), g("resource-id"), [int(v) for v in re.findall(r"\d+", g("bounds"))]
def shot(n):
    d = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
    im = Image.open(io.BytesIO(d)).convert("RGB"); im = im.resize((720, im.height * 720 // im.width), Image.LANCZOS)
    b = io.BytesIO(); im.save(b, "WEBP", quality=86, method=6); s = base64.b64encode(b.getvalue()).decode()
    for i in range(0, len(s), 3000): print(f"IMG {n} {s[i:i+3000]}")
    print("TXT", n, " | ".join(t or c for t, c, _, _ in nodes(ui()) if t or c)[:900], flush=True)
def tap(p, wait=3, tries=6):
    for _ in range(tries):
        for t, c, r, b in nodes(ui()):
            if b and (re.search(p, t) or re.search(p, c) or re.search(p, r)):
                sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}"); print("TAP", p, t or c or r, flush=True); time.sleep(wait); return True
        time.sleep(2)
    print("NOTAP", p, flush=True); return False
def step(f):
    try: f()
    except Exception as e: print("ERR", f.__name__, repr(e)[:300], flush=True)
URL = "https://xq55page.github.io/xq55-mybox/XQ55_My_Box.apk"
urllib.request.urlretrieve(URL, "/tmp/box.apk")
print("LOCALE", sh("getprop persist.sys.locale; getprop ro.build.version.release"))
sh("settings put global sysui_demo_allowed 1")
for c in ("enter", "clock -e hhmm 1200", "battery -e level 100 -e plugged false", "network -e wifi show -e level 4 -e mobile hide", "notifications -e visible false"):
    sh("am broadcast -a com.android.systemui.demo -e command " + c)
def chrome():
    sh("echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line; am set-debug-app --persistent com.android.chrome")
    sh("pm grant com.android.chrome android.permission.POST_NOTIFICATIONS")
    sh(f"am start -a android.intent.action.VIEW -d {URL} -p com.android.chrome"); time.sleep(15)
    shot("c1")
    if tap("تنزيل على أي حال|على أيّ حال|على أي حال|^تنزيل$|Download anyway|^Download$", 10, 3): shot("c2")
    if tap("^فتح|^Open", 5, 5): shot("c3")
def files():
    adb("push", "/tmp/box.apk", "/sdcard/Download/XQ55_My_Box.apk")
    sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/XQ55_My_Box.apk")
    sh("am start -n com.google.android.documentsui/com.android.documentsui.files.FilesActivity"); time.sleep(6)
    shot("f1"); tap(r"XQ55_My_Box.*apk", 5, 3); shot("f2")
    tap("^الإعدادات$|^الإعدادات|^Settings", 4, 3); shot("f3")
    tap("السماح من هذا المصدر|السماح|Allow from", 3, 2); shot("f4")
    sh("input keyevent 4"); time.sleep(4); shot("f5")
    tap("^تثبيت$|^Install$", 12, 3); shot("f6")
    time.sleep(6); shot("f7")
def setting(n, cmd, w=5):
    def f(): sh("am start -W " + cmd); time.sleep(w); shot(n)
    f.__name__ = n; return f
def bad():
    open("/tmp/bad.apk", "wb").write(open("/tmp/box.apk", "rb").read()[:700000])
    adb("push", "/tmp/bad.apk", "/sdcard/Download/Broken.apk")
    sh("input keyevent 3; am force-stop com.google.android.documentsui")
    sh("am start -n com.google.android.documentsui/com.android.documentsui.files.FilesActivity"); time.sleep(5)
    tap("Broken", 6, 3); shot("b1"); tap("^تثبيت$|^تحديث$", 8, 1); shot("b2")
def store():
    sh("am start -n com.xq55.mybox/.MainActivity"); time.sleep(9); shot("s1")
    tap("^السماح$|^Allow$", 3, 1); tap("^تثبيت$", 12, 3); shot("s2")
A = "-a android.settings."
for f in (chrome, files,
    setting("u0", A + "MANAGE_UNKNOWN_APP_SOURCES"),
    setting("u1", A + "MANAGE_UNKNOWN_APP_SOURCES -d package:com.android.chrome"),
    setting("p1", "-a com.google.android.gms.settings.VERIFY_APPS_SETTINGS", 8),
    setting("p2", "-n com.google.android.gms/.security.settings.VerifyAppsSettingsActivity", 8),
    setting("a1", A + "ADVANCED_PROTECTION_SETTINGS"),
    setting("d1", A + "DEVICE_INFO_SETTINGS"),
    bad, store,
    setting("u2", A + "MANAGE_UNKNOWN_APP_SOURCES -d package:com.xq55.mybox")): step(f)
