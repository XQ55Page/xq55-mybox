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
print("SET", adb("root")); time.sleep(4); adb("wait-for-device")
print("SET", sh("setprop persist.sys.locale ar-SA; settings put system system_locales ar-SA; setprop ctl.restart zygote")); time.sleep(20)
for _ in range(60):
    if sh("getprop sys.boot_completed").strip() == "1" and "mCurrentFocus" in sh("dumpsys window"): break
    time.sleep(3)
time.sleep(25); sh("input keyevent 82; input keyevent 3"); time.sleep(4)
print("SET now", sh("getprop persist.sys.locale; am get-config | head -2; pm path com.android.chrome").replace("\n", " "))
sh("settings put global sysui_demo_allowed 1")
for c in ("enter", "clock -e hhmm 1200", "battery -e level 100 -e plugged false", "network -e wifi show -e level 4 -e mobile hide", "notifications -e visible false"):
    sh("am broadcast -a com.android.systemui.demo -e command " + c)
def chrome():
    sh("echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line; am set-debug-app --persistent com.android.chrome")
    sh("pm grant com.android.chrome android.permission.POST_NOTIFICATIONS")
    sh(f"am start -a android.intent.action.VIEW -d {URL} -p com.android.chrome")
    ok = False
    for _ in range(12):
        d = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
        hit = [b for t, c, r, b in nodes(ui()) if re.search("^فتح$|^Open$", t)]
        if hit:
            b = hit[0]; sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}"); ok = True; print("TAP chrome open", flush=True); time.sleep(5); break
        time.sleep(1)
    if not ok:
        shot("c1"); adb("push", "/tmp/box.apk", "/sdcard/Download/XQ55_My_Box.apk")
        sh("am start -n com.google.android.documentsui/com.android.documentsui.files.FilesActivity"); time.sleep(6); tap(r"XQ55_My_Box.*apk", 5, 3)
    shot("c2")
    tap("^الإعدادات|^الضبط|^Settings$", 4, 3); shot("c3")
    tap("السماح|Allow from", 4, 2); shot("c4")
    tap("^تثبيت$|^Install$", 4, 3); shot("c5"); time.sleep(8); shot("c6")
    if tap("تفاصيل|details", 3, 1): shot("c7")
def setting(n, cmd, w=5):
    def f(): sh("input keyevent 3"); print("AM", n, sh("am start -W " + cmd).replace("\n", " ")[:300]); time.sleep(w); shot(n)
    f.__name__ = n; return f
def bad():
    open("/tmp/bad.apk", "wb").write(open("/tmp/box.apk", "rb").read()[:700000])
    adb("push", "/tmp/bad.apk", "/sdcard/Download/Broken.apk")
    sh("input keyevent 3; am force-stop com.google.android.documentsui")
    sh("am start -n com.google.android.documentsui/com.android.documentsui.files.FilesActivity"); time.sleep(5)
    tap("Broken", 6, 3); shot("b1"); tap("^تثبيت$|^تحديث$", 8, 1); shot("b2")
def store():
    sh("am force-stop com.google.android.packageinstaller; input keyevent 3"); print(adb("install", "/tmp/box.apk"))
    sh("am start -n com.xq55.mybox/com.xq55.mybox.MainActivity"); time.sleep(9); shot("s1")
    tap("^السماح$|^Allow$", 3, 1); tap("^تثبيت$", 12, 3); shot("s2")
A = "-a android.settings."
def protect():
    print("AM", sh("am start -W -a com.google.android.gms.settings.VERIFY_APPS_SETTINGS")); time.sleep(8); shot("p1")
    sh("input tap 65 200"); time.sleep(5); shot("p3")
def security():
    sh("input keyevent 3; am start -W -a android.settings.SECURITY_SETTINGS"); time.sleep(6); shot("a1")
    for _ in range(3):
        if tap("الحماية المتقدمة|Advanced Protection", 5, 1): shot("a2"); return
        sh("input swipe 540 1900 540 700 400"); time.sleep(2)
for f in (chrome,
    setting("u0", A + "MANAGE_UNKNOWN_APP_SOURCES"),
    setting("u1", A + "MANAGE_UNKNOWN_APP_SOURCES -d package:com.android.chrome"),
    protect, security,
    store,
    setting("u2", A + "MANAGE_UNKNOWN_APP_SOURCES -d package:com.xq55.mybox"), bad): step(f)
