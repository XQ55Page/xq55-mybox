"""Temporary check: opens XQ55 Browser 5.3 and 5.4 many times and logs why it closes by itself."""
import subprocess, time, urllib.request
P = "com.xq55.browser"
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, errors="replace", timeout=180)
    return (r.stdout + r.stderr).strip()
def sh(c): return adb("shell", c)
U = "https://github.com/XQ55Page/xq55-mybox/releases/download/"
for tag, v in (("xq55-browser-v5.3-36", "5.3"), ("xq55-browser-v5.4-37", "5.4")):
    urllib.request.urlretrieve(f"{U}{tag}/xq55-browser-{v}.apk", f"/tmp/{v}.apk")
bad = {"5.3": 0, "5.4": 0}; n = {"5.3": 0, "5.4": 0}
for block in range(3):
    for v in ("5.3", "5.4"):
        adb("uninstall", P); print(v, adb("install", "-g", f"/tmp/{v}.apk")[-20:], flush=True)
        for i in range(12):
            lang = "ar" if i % 2 == 0 else "en"
            sh(f"am force-stop {P}")
            sh(f"cmd locale set-app-locales {P} --user 0 --locales {lang}")
            adb("logcat", "-b", "all", "-c")
            m = sh(f"monkey -p {P} -c android.intent.category.LAUNCHER 1")
            time.sleep(8)
            n[v] += 1
            if not sh(f"pidof {P}"):
                bad[v] += 1
                print(f"CLOSED {v} block {block} open {i} {lang} | {m[-150:]!r}", flush=True)
                log = adb("logcat", "-d", "-b", "all")
                keep = [l for l in log.splitlines() if any(k in l for k in (P, "am_", "wm_", "FATAL", "DEBUG", "lowmemory", "webview", "WebView", "chromium", "locale", "Killing", "Force stopping"))]
                print("\n".join("LOG " + l[:300] for l in keep[:220]), flush=True)
            else:
                sh("input keyevent KEYCODE_HOME")
        print("COUNT closed", bad, "of", n, flush=True)
