#!/usr/bin/env python3
"""On a running emulator: for every app in repo/apps.json install the previous
release (if any), update it to the listed one, open it, and check it stays up.
Writes shots/<package>.png and prints a table; exits 1 if any app fails."""
import json, os, re, subprocess, sys, time, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = os.environ["GITHUB_REPOSITORY"]
OUT = os.path.join(ROOT, "shots"); os.makedirs(OUT, exist_ok=True)
STORE_KEY = os.environ.get("STORE_CERT_SHA256", "").lower()

def sh(*a, check=True, timeout=300):
    r = subprocess.run(list(a), capture_output=True, text=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError(f"{' '.join(a)}: {r.stdout[-400:]} {r.stderr[-400:]}")
    return r.stdout

def adb(*a, **k): return sh("adb", *a, **k)

def get(url, path):
    urllib.request.urlretrieve(url, path); return path

def releases():
    out = json.loads(sh("gh", "api", "--paginate", f"repos/{REPO}/releases?per_page=100"))
    return [r for r in out if not r["draft"] and not r["prerelease"]]

def badging(apk):
    b = sh("aapt2", "dump", "badging", apk)
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)'", b)
    return m.group(1), int(m.group(2))

def cert(apk):
    o = sh("apksigner", "verify", "--print-certs", apk)
    m = re.search(r"SHA-256 digest: ([0-9a-f]+)", o)
    return m.group(1) if m else ""

def installed_code(pkg):
    o = adb("shell", "dumpsys", "package", pkg, check=False)
    m = re.search(r"versionCode=(\d+)", o)
    return int(m.group(1)) if m else None

index = json.load(open(os.path.join(ROOT, "repo", "apps.json")))["apps"]
rels = releases()
work = os.path.join(ROOT, "apks"); os.makedirs(work, exist_ok=True)
rows, bad = [], 0
OFFLINE_ONLY = os.environ.get("ONLY") == "offline"  # the quick run: just the store without internet
for app in [] if OFFLINE_ONLY else index:
    if "assetId" not in app:  # only announced: there is no file to install yet
        continue
    pkg, code, name = app["packageName"], app["versionCode"], app["name"]
    notes = []
    try:
        new = get(app["apkUrl"], os.path.join(work, f"{pkg}-{code}.apk"))
        p, c = badging(new)
        if (p, c) != (pkg, code):
            raise RuntimeError(f"APK is {p} {c}, index says {pkg} {code}")
        if STORE_KEY and cert(new) != STORE_KEY:
            raise RuntimeError("not signed with the store key")
        # The newest older release of the same package, to test an update over it.
        asset = app["apkUrl"].rsplit("/", 1)[1]
        prefix = re.sub(r"[0-9.]*\.apk$", "", asset)
        cands = [(r["published_at"], a["browser_download_url"]) for r in rels for a in r["assets"]
                 if a["name"].startswith(prefix) and a["name"].endswith(".apk")
                 and a["browser_download_url"] != app["apkUrl"]]
        older = None
        for _, url in sorted(cands, reverse=True):
            tmp = get(url, os.path.join(work, "older.apk"))
            p2, c2 = badging(tmp)
            if p2 == pkg and c2 < code:
                older = (url, c2, tmp); break
        adb("uninstall", pkg, check=False)
        if older:
            adb("install", "-g", older[2])
            notes.append(f"installed {older[1]}")
        adb("install", "-r", "-g", new)
        got = installed_code(pkg)
        if got != code:
            raise RuntimeError(f"after install the phone has {got}, expected {code}")
        notes.append(f"updated to {code}" if older else f"installed {code}")
        adb("logcat", "-c", check=False)
        launch = adb("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1", check=False)
        if "No activities found" in launch:
            notes.append("no app icon to open")
            adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)
            rows.append((name, app["versionName"], "OK", "; ".join(notes)))
            continue
        time.sleep(8)
        pid = adb("shell", "pidof", pkg, check=False).strip()
        crash = adb("logcat", "-d", "-b", "crash", check=False)
        if f"Process: {pkg}" in crash:
            raise RuntimeError("crashed on start:\n" + crash[-1500:])
        if not pid:
            raise RuntimeError("not running after opening it")
        with open(os.path.join(OUT, f"{pkg}.png"), "wb") as f:
            f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
        if pkg == "com.xq55.mybox":
            time.sleep(6)
            ui = ""
            for _ in range(4):  # read the list, scrolling down between reads
                adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
                ui += adb("shell", "cat", "/sdcard/ui.xml", check=False)
                w, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
                adb("shell", "input", "swipe", str(w // 2), str(h * 4 // 5), str(w // 2), str(h // 4), "600", check=False)
                time.sleep(2)
            shown = sorted(set(re.findall(r'text="(XQ55[^"]*)"', ui)))
            notes.append("store shows: " + ", ".join(shown))
            missing = [a["name"] for a in index if a["name"] not in ui and a["packageName"] != pkg]
            with open(os.path.join(OUT, f"{pkg}.png"), "wb") as f:
                f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
            notes.append("store lists every app" if not missing else "store screen misses: " + ", ".join(missing))
        adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)
        rows.append((name, app["versionName"], "OK", "; ".join(notes)))
    except Exception as e:
        bad += 1
        rows.append((name, app["versionName"], "FAIL", f"{'; '.join(notes)} {e}"))

# Second check, as a person does it: open the store, tap Install on every app at once,
# answer each confirmation, and wait until all of them are installed.
dump_errors = 0
def ui():
    # Never read an old dump: a failed dump would show a screen that is no longer there.
    global dump_errors
    adb("shell", "rm", "-f", "/sdcard/ui.xml", check=False)
    out = adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/ui.xml", check=False)
    if "<hierarchy" not in xml:
        dump_errors += 1
        if dump_errors <= 5:
            print("screen dump failed:", out.strip()[-200:], flush=True)
        return ""
    return xml

def tap_texts(xml, texts, most=99):
    n = 0
    for node in re.findall(r"<node [^>]*>", xml):
        t = re.search(r'text="([^"]*)"', node)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if t and b and t.group(1) in texts:
            x1, y1, x2, y2 = map(int, b.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2), check=False)
            n += 1
            if n == most:
                break
            time.sleep(0.3)
    return n

def changed_since_start():
    """Apps added, released or withdrawn in the store list while this check runs, as {package: name}.
    The store on the phone reads the list as it is now, the check the one it started with."""
    try:
        now = json.loads(sh("gh", "api", "-H", "Accept: application/vnd.github.raw+json",
                            f"repos/{REPO}/contents/repo/apps.json"))["apps"]
    except Exception as e:
        print("could not read the list as it is now:", str(e)[-200:], flush=True)
        return {}
    before = {a["packageName"]: a.get("available", True) for a in index}
    after = {a["packageName"]: a.get("available", True) for a in now}
    names = {a["packageName"]: a["name"] for a in index + now}
    return {p: n for p, n in names.items() if before.get(p) != after.get(p)}

def install_buttons(xml):
    """The app name above each Install button in the store's list; "" when it is off the screen."""
    texts = [t for t in re.findall(r'text="([^"]*)"', xml) if t]
    out, name = [], ""
    for i, t in enumerate(texts):
        if re.match(r"Version\s", t):  # a card reads: name, summary, version, button
            name = texts[i - 2] if i >= 2 else ""
        elif t == "Install":
            out.append(name)
            name = ""
    return out

store = "com.xq55.mybox"
others = [a["packageName"] for a in index if a["packageName"] != store and a.get("available", True)]
# Apps marked "coming soon" must show Soon and must not get installed from the store.
soon = [a["packageName"] for a in index if not a.get("available", True)]
if OFFLINE_ONLY:  # install the store and let it load the list once
    mine = next(a for a in index if a["packageName"] == store)
    adb("install", "-r", "-g", get(mine["apkUrl"], os.path.join(work, "store.apk")))
    adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    for _ in range(30):
        time.sleep(2)
        if re.search(r'text="(Install|Open)"', ui()):
            break
elif installed_code(store) is not None:
    for p in others + soon:
        adb("uninstall", p, check=False)
    adb("shell", "appops", "set", store, "REQUEST_INSTALL_PACKAGES", "allow", check=False)
    print("appops:", adb("shell", "appops", "get", store, "REQUEST_INSTALL_PACKAGES", check=False).strip())
    adb("shell", "pm", "grant", store, "android.permission.POST_NOTIFICATIONS", check=False)
    adb("logcat", "-c", check=False)
    adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    for _ in range(30):  # wait until the list has loaded
        time.sleep(2)
        if re.search(r'text="(Install|Open)"', ui()):
            break
    w, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
    tapped = 0
    for _ in range(4):
        xml = ui()
        if store not in xml or "packageinstaller" in xml:
            break  # a confirmation is opening: don't swipe it away
        tapped += tap_texts(xml, {"Install"})
        time.sleep(1)
        xml = ui()
        if store not in xml or "packageinstaller" in xml:
            break
        adb("shell", "input", "swipe", str(w // 2), str(h * 4 // 5), str(w // 2), str(h // 4), "600", check=False)
        time.sleep(1)
    start, confirms, retaps, looks = time.time(), 0, 0, 0
    while time.time() - start < 300:
        left = [p for p in others if installed_code(p) is None]
        if not left:
            break
        xml = ui()
        step = int(time.time() - start)
        if step < 60:
            pk = sorted(set(re.findall(r'package="([^"]+)"', xml)))
            tx = [t for t in re.findall(r'text="([^"]+)"', xml)][:24]
            focus = re.findall(r"mCurrentFocus=.*|ResumedActivity: .*", adb("shell", "dumpsys", "window", "windows", check=False) + adb("shell", "dumpsys", "activity", "activities", check=False))
            print(f"[{step}s] screen={pk} texts={tx} focus={[f.strip()[:120] for f in focus[:3]]}", flush=True)
        if "packageinstaller" in xml:
            confirms += tap_texts(xml, {"Install", "Update", "INSTALL", "UPDATE"})
        elif store in xml:
            if "Working" in xml or 'text="Cancel"' in xml:
                pass  # an install is under way: leave the screen alone, as a person would
            elif 'content-desc="Back"' in xml:
                adb("shell", "input", "keyevent", "KEYCODE_BACK", check=False)  # a tap opened an app's page: back to the list
            # One at a time: its file may be here already, and a second tap would land beside the
            # confirmation that opens at once, which turns the install down.
            elif tap_texts(xml, {"Install"}, 1):
                retaps += 1
            else:
                down = looks // 4 % 2  # four screens up to the top, then four down, and again
                looks += 1
                y1, y2 = (h * 4 // 5, h // 4) if down else (h // 4, h * 4 // 5)
                adb("shell", "input", "swipe", str(w // 2), str(y1), str(w // 2), str(y2), "600", check=False)
        else:
            adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
        time.sleep(2)
    log = adb("logcat", "-d", "-v", "brief", "-b", "main,system,crash", check=False)
    keep = [l for l in log.splitlines() if "AndroidRuntime" not in l and re.search(
        r"PackageInstaller|InstallStart|Background activity|Abort background|xq55|confirm|FATAL", l, re.I)]
    mine = [l for l in log.splitlines() if "XQ55Store" in l]
    sysl = [l for l in log.splitlines() if "XQ55Store" in l or re.search(
        r"packageinstaller|InstallStart|InstallInstalling|Background activity|BAL_|START u0|Abort|PackageInstallerSession", l, re.I)]
    print("---- system log (first 60) ----\n" + "\n".join(sysl[:60]) + "\n---- end ----", flush=True)
    print("---- store log ----\n" + "\n".join(mine[-80:]) + "\n---- end ----", flush=True)
    # The store must see what it installed: every app should now offer Open, none Install.
    adb("shell", "am", "force-stop", store, check=False)
    adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    time.sleep(10)
    seen, buttons = "", []
    for _ in range(3):
        xml = ui()
        seen += xml
        buttons += install_buttons(xml)
        adb("shell", "input", "swipe", str(w // 2), str(h * 4 // 5), str(w // 2), str(h // 4), "600", check=False)
        time.sleep(2)
    changed = changed_since_start()
    if changed:  # a button without a name above it may be one of theirs
        print("changed in the store list during this check, not counted:", ", ".join(changed.values()), flush=True)
        buttons = [b for b in buttons if b and b not in changed.values()]
    others = [p for p in others if p not in changed]
    soon = [p for p in soon if p not in changed]
    left = [p for p in others if installed_code(p) is None]
    if buttons and not left:
        left = ["store still shows Install for " + ", ".join(sorted({b or "an app" for b in buttons}))]
    for p in soon:
        if installed_code(p) is not None:
            left.append(f"{p} is coming soon but got installed")
    if soon and 'text="Soon"' not in seen:
        left.append("no Soon button for the coming-soon apps")
    with open(os.path.join(OUT, "store-after-install-all.png"), "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    res = "OK" if not left else "FAIL"
    bad += bool(left)
    rows.append(("Install all from the store", "", res,
                 f"tapped {tapped}, confirmed {confirms}, tapped again {retaps}, "
                 f"{len(others) - len(left)}/{len(others)} installed in {int(time.time() - start)}s, "
                 f"{sum('Session was abandoned' in l for l in mine)} confirmation(s) dropped by the store"
                 + (f"; changed during the check: {', '.join(changed.values())}" if changed else "")
                 + (f"; missing: {', '.join(left)}" if left else "")))

# Third check: without internet the store still lists the apps from its saved list and says so,
# and coming back to it with internet refreshes the list without a tap.
if installed_code(store) is not None:
    def net(on):
        for kind in ("wifi", "data"):
            adb("shell", "svc", kind, "enable" if on else "disable", check=False)
        time.sleep(8)
    def wait_for(test, tries=15):
        for _ in range(tries):
            xml = ui()
            if store in xml and test(xml):
                return xml
            time.sleep(2)
        return ""
    def open_store():
        adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    saved = "This is the last saved one"
    try:
        net(False)
        adb("shell", "am", "force-stop", store, check=False)
        open_store()
        offline = wait_for(lambda x: saved in x and "XQ55 Browser" in x, 30)
        print("without internet, screen shows:", re.findall(r'text="([^"]+)"', offline or ui())[:30])
        print("still connected:", adb("shell", "ping", "-c", "1", "-W", "3", "8.8.8.8", check=False).strip()[-200:],
              re.findall(r"NetworkAgentInfo\{[^}]{0,160}", adb("shell", "dumpsys", "connectivity", check=False))[:3])
        print("store log:", "\n".join(l for l in adb("logcat", "-d", "-v", "time", check=False).splitlines() if "XQ55Store" in l)[-1500:])
        with open(os.path.join(OUT, "store-offline.png"), "wb") as f:
            f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
        adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)
    finally:
        net(True)
    open_store()
    back = wait_for(lambda x: saved not in x and "XQ55 Browser" in x)
    ok = bool(offline and back)
    bad += not ok
    rows.append(("Store without internet", "", "OK" if ok else "FAIL",
                 f"saved list shown: {bool(offline)}, refreshed on return: {bool(back)}"))

# Fourth check: Dark and Light in the store's menu change its look at once, and the choice stays.
if installed_code(store) is not None:
    import struct
    def background():
        """Brightness 0-255 of the store's background, beside the cards."""
        raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True).stdout
        w, h = struct.unpack("<II", raw[:8])
        head = len(raw) - w * h * 4
        at = head + (int(h * 0.6) * w + 6) * 4
        return sum(raw[at:at + 3]) // 3
    def choose(label):
        for node in re.findall(r"<node [^>]*>", wait_for(lambda x: 'content-desc="More options"' in x)):
            if 'content-desc="More options"' in node:
                x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2), check=False)
        tap_texts(wait_for(lambda x: f'text="{label}"' in x), {label})
        time.sleep(4)
        adb("shell", "screencap", "-p", "/sdcard/s.png", check=False)
        adb("pull", "/sdcard/s.png", os.path.join(OUT, f"store-{label}.png"), check=False)
    looks = {"start": background()}
    choose("Dark"); looks["dark"] = background()
    adb("shell", "am", "force-stop", store, check=False)
    adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    wait_for(lambda x: "XQ55 Browser" in x); looks["dark after restart"] = background()
    choose("Light"); looks["light"] = background()
    adb("shell", "cmd", "uimode", "night", "yes", check=False)
    time.sleep(3); looks["light on a dark phone"] = background()
    choose("Same as device"); looks["dark as the phone"] = background()
    adb("shell", "cmd", "uimode", "night", "no", check=False)
    time.sleep(3); looks["light as the phone"] = background()
    ok = looks["light on a dark phone"] > 200 and looks["dark as the phone"] < 60 and looks["light as the phone"] > 200 \
        and looks["start"] > 200 and looks["dark"] < 60 and looks["dark after restart"] < 60 and looks["light"] > 200
    bad += not ok
    rows.append(("Light and dark", "", "OK" if ok else "FAIL", ", ".join(f"{k}: {v}" for k, v in looks.items())))

    # From Android 12 the phone's colours are the store's own, also after an update; XQ55's are a choice that stays.
    def header():
        """Brightness 0-255 of the store's header at its edge: black in XQ55's colours, light in the phone's."""
        raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True).stdout
        w, h = struct.unpack("<II", raw[:8])
        at = len(raw) - w * h * 4 + (int(h * 0.07) * w + 6) * 4
        return sum(raw[at:at + 3]) // 3
    def toggle(label):
        choose(label)
        if f'text="{label}"' in ui():
            adb("shell", "input", "keyevent", "KEYCODE_BACK", check=False)  # the menu stays open: close it
            time.sleep(2)
    if int(adb("shell", "getprop", "ro.build.version.sdk").strip()) >= 31:
        colours = {"start": header()}
        toggle("XQ55 colours"); colours["XQ55 chosen"] = header()
        adb("shell", "am", "force-stop", store, check=False)
        adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
        wait_for(lambda x: "XQ55 Browser" in x); colours["XQ55 after restart"] = header()
        toggle("XQ55 colours"); colours["turned off"] = header()
        ok = colours["start"] > 200 and colours["XQ55 chosen"] < 60 and colours["XQ55 after restart"] < 60 and colours["turned off"] > 200
        bad += not ok
        rows.append(("Phone colours and XQ55 colours", "", "OK" if ok else "FAIL", ", ".join(f"{k}: {v}" for k, v in colours.items())))

# Fifth check: on a slow connection, cancel the largest app's download, start it again, and
# see it continue from where it stopped and install.
if installed_code(store) is not None:
    big = max((a for a in index if a["packageName"] in others), key=lambda a: a["size"])
    def button(label):
        """Taps [label] on the big app's card, scrolling to it; True when tapped."""
        w, h = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())
        for i in range(8):
            xml = ui()
            at = {}
            for node in re.findall(r"<node [^>]*>", xml) if store in xml and "packageinstaller" not in xml else []:
                t = re.search(r'text="([^"]*)"', node); b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
                if t and b and t.group(1) in (big["name"], label):
                    x1, y1, x2, y2 = map(int, b.groups())
                    at.setdefault(t.group(1), []).append(((x1 + x2) // 2, (y1 + y2) // 2))
            if big["name"] in at:
                y0 = at[big["name"]][0][1]
                near = [p for p in at.get(label, []) if abs(p[1] - y0) < h // 14]
                if near:
                    adb("shell", "input", "tap", *map(str, near[0]), check=False)
                    return True
                if y0 < h * 2 // 3:
                    time.sleep(1)
                    continue
                # The name is at the bottom edge and its button may still be under it.
            y1, y2 = (h * 3 // 4, h // 2) if i < 5 else (h // 2, h * 3 // 4)
            adb("shell", "input", "swipe", str(w // 2), str(y1), str(w // 2), str(y2), "600", check=False)
            time.sleep(1)
        print(f"no {label} button for {big['name']}; screen:", re.findall(r'text="([^"]+)"', xml)[:40])
        return False
    def partial():
        """The part of the download kept on the phone (the test phone allows root)."""
        return adb("shell", "ls", "-l", f"/data/data/{store}/cache/apks/", check=False).strip().replace("\n", " / ")
    def slow(on):
        """Lets only some of the incoming packets through, so a download takes a while."""
        for tool in ("iptables", "ip6tables"):
            # Each goes in at the top, so the one that lets some through ends up first.
            for rule in (["-p", "tcp", "--sport", "443", "-j", "DROP"],
                         ["-p", "tcp", "--sport", "443", "-m", "limit", "--limit", "150/s", "--limit-burst", "50", "-j", "ACCEPT"]):
                r = subprocess.run(["adb", "shell", tool, *(["-I"] if on else ["-D"]), "INPUT", *rule], capture_output=True, text=True)
                if r.returncode:
                    print("slow:", tool, (r.stdout + r.stderr).strip()[-200:])
    steps = {}
    adb("root", check=False); time.sleep(4); adb("wait-for-device")
    try:
        adb("uninstall", big["packageName"], check=False)
        adb("shell", "appops", "set", store, "REQUEST_INSTALL_PACKAGES", "allow", check=False)
        adb("logcat", "-c", check=False)
        adb("shell", "am", "force-stop", store, check=False)
        adb("shell", "monkey", "-p", store, "-c", "android.intent.category.LAUNCHER", "1", check=False)
        wait_for(lambda x: "XQ55 Browser" in x)
        slow(True)
        steps["started"] = button("Install")
        for _ in range(60):  # until something of it is on the phone
            if re.search(r" [1-9]\d{5,} ", partial()):
                break
            time.sleep(0.5)
        print("before cancel:", partial())
        steps["cancelled"] = steps["started"] and button("Cancel")
        time.sleep(2)
        print("after cancel:", partial())
        steps["button back"] = steps["cancelled"] and button("Install")
        time.sleep(4)
    finally:
        slow(False)
    end = time.time() + 150
    while time.time() < end and installed_code(big["packageName"]) is None:
        xml = ui()
        if "packageinstaller" in xml:
            tap_texts(xml, {"Install", "INSTALL"})
        time.sleep(2)
    steps["installed"] = (installed_code(big["packageName"]) or 0) >= big["versionCode"]  # newer when it came out meanwhile
    log = adb("logcat", "-d", "-v", "brief", check=False)
    cont = re.findall(r"download continues from (\d+) of (\d+)", log)
    steps["continued"] = bool(cont)
    ok = all(steps.values())
    bad += not ok
    if not ok:
        print("cancel check, store log:", "\n".join(l for l in log.splitlines() if "XQ55Store" in l)[-2000:])
    rows.append(("Cancel and continue a download", big["name"], "OK" if ok else "FAIL",
                 ", ".join(f"{k}: {v}" for k, v in steps.items()) + (f", from byte {cont[0][0]} of {cont[0][1]}" if cont else "")))

summary = ["| App | Version | Result | Notes |", "|---|---|---|---|"] + [f"| {a} | {b} | {c} | {d} |" for a, b, c, d in rows]
print("\n".join(summary))
if os.environ.get("GITHUB_STEP_SUMMARY"):
    open(os.environ["GITHUB_STEP_SUMMARY"], "a").write("\n".join(summary) + "\n")
sys.exit(1 if bad else 0)
