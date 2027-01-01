import json,os,re,subprocess,time
S="com.xq55.mybox"; C="com.xq55.click"; N="com.xq55.news"; F="com.xq55.filemanager"
def adb(*a,t=120):
    try: r=subprocess.run(["adb",*a],capture_output=True,text=True,timeout=t); return r.stdout+r.stderr
    except subprocess.TimeoutExpired: return "TIMEOUT"
def sh(c,t=120): return adb("shell",c,t=t)
def host(c): r=subprocess.run(c,shell=True,capture_output=True,text=True); return (r.stdout+r.stderr).strip()
apps={a["packageName"]:a for a in json.load(open("repo/apps.json"))["apps"]}
def code(p):
    m=re.search(r"versionCode=(\d+)",sh(f"dumpsys package {p}")); return int(m.group(1)) if m else None
def ui():
    sh("rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml"); return sh("cat /sdcard/u.xml")
def nodes(x):
    for n in re.findall(r"<node [^>]*>",x):
        t=re.search(r'text="([^"]*)"',n)[1]; d=re.search(r'content-desc="([^"]*)"',n)[1]; b=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()))
        yield t or d,((b[0]+b[2])//2,(b[1]+b[3])//2),n
def texts(x): return [t for t,_,_ in nodes(x) if t][:45]
def wait(t,test):
    end=time.time()+t
    while time.time()<end:
        r=test()
        if r: return r
        time.sleep(.5)
def log(k=14): return "\n".join([l for l in adb("logcat","-d","-v","time").splitlines() if "XQ55Store" in l][-k:])
def crash(): return [l for l in adb("logcat","-d","-b","crash").splitlines() if S in l][:5]
def launch(): sh(f"monkey -p {S} -c android.intent.category.LAUNCHER 1")
def net(on):
    for k in ("wifi","data"): sh(f"svc {k} {'enable' if on else 'disable'}")
    time.sleep(6 if on else 2)
def slow(rate):
    dev=host("ip route show default | awk '{print $5}' | head -1")
    host(f"sudo tc qdisc add dev {dev} clsact; sudo tc filter del dev {dev} ingress")
    if rate: print("  slow",rate,host(f"sudo tc filter add dev {dev} ingress protocol ip prio 1 u32 match u32 0 0 police rate {rate} burst 200k drop flowid :1"))
def swipe(a,b,ms):
    w,h=map(int,re.findall(r"(\d+)x(\d+)",sh("wm size"))[-1]); sh(f"input swipe {w//2} {int(h*a)} {w//2} {int(h*b)} {ms}")
def card(name,button):
    """The place of [button] on the card of [name], scrolling down to find it."""
    for _ in range(9):
        on=False; x=ui()
        for t,p,_ in nodes(x):
            if t==name: on=True
            elif t.startswith("XQ55 "): on=False
            elif on and t==button: return p
        if "packageinstaller" in x: return None
        swipe(.75,.35,500); time.sleep(1)
def top():
    for _ in range(5): swipe(.35,.85,200)
def fresh():
    slow(None); net(True)
    for p in (C,N,F): adb("uninstall",p)
    sh(f"am force-stop {S}; pm clear {S}; appops set {S} REQUEST_INSTALL_PACKAGES allow"); sh(f"pm grant {S} android.permission.POST_NOTIFICATIONS")
    adb("logcat","-c"); launch()
    ok=wait(60,lambda:"Install" in texts(ui()) or None)
    if not ok:
        x=ui(); print("  NOT READY",sorted(set(re.findall(r'package="([^"]+)"',x))),texts(x),"\n  dump:",sh("uiautomator dump /sdcard/u.xml").strip()[-200:],"\n  focus:",re.findall(r"mCurrentFocus=.*",sh("dumpsys window")),"\n  anr:",[l[:200] for l in adb("logcat","-d").splitlines() if "ANR in" in l][:4])
        sh("input keyevent KEYCODE_HOME"); time.sleep(3); launch(); ok=wait(60,lambda:"Install" in texts(ui()) or None); print("  second try",ok)
    return ok
def confirm_until(done,t):
    end=time.time()+t
    while time.time()<end:
        if done(): return True
        x=ui()
        if "packageinstaller" in x:
            for t_,(a,b),_ in nodes(x):
                if t_.lower() in ("install","update"): sh(f"input tap {a} {b}"); break
    print("  not done; screen",texts(ui())); return False
def tap(name,button="Install"):
    p=card(name,button)
    for _ in range(5): # the list may still be moving
        q=card(name,button)
        if q==p: break
        p=q
    if not p: print("  no",button,"for",name,texts(ui())); return False
    sh(f"input tap {p[0]} {p[1]}"); return True
def part(p): # bytes of the download so far
    return sh(f"run-as {S} ls -l cache/apks").strip()
def size(p):
    m=re.search(r"\s(\d+)\s\S+\s\S+\s"+re.escape(p),part(p)); return int(m.group(1)) if m else 0
res={}
def scene(f):
    t=time.time(); print("=====",f.__name__,f.__doc__,flush=True)
    try: r=f()
    except Exception as e: r=f"error {e!r}"
    c=crash()
    res[f.__name__]=r if not c else f"CRASH {c}"; print("  ->",res[f.__name__],f"{time.time()-t:.0f}s\n"+log(),flush=True)

def gone_list():
    "the list on screen names a file that is no longer there"
    assert fresh(); sh(f"am force-stop {S}")
    d=json.loads(sh(f"run-as {S} cat no_backup/apps.json"))
    for a in d["apps"]:
        if a["packageName"]==C: a["apkUrl"]=a["apkUrl"].replace("v5.12-48","v5.11-1"); a["sha256"]="0"*64; a["versionName"]="5.11.9"
    open("a.json","w").write(json.dumps(d)); adb("push","a.json","/data/local/tmp/a.json"); sh(f"chmod 644 /data/local/tmp/a.json; run-as {S} cp /data/local/tmp/a.json no_backup/apps.json")
    net(False); launch()
    print("  saved list:",wait(60,lambda:[t for t in texts(ui()) if "last saved" in t] or None))
    p=card("XQ55 Click","Install"); net(True); time.sleep(4); sh(f"input tap {p[0]} {p[1]}")
    return confirm_until(lambda:code(C)==apps[C]["versionCode"],90)
def cut_network():
    "the network goes away in the middle and comes back"
    assert fresh(); slow("8mbit"); assert tap("XQ55 News")
    a=wait(60,lambda:size(N) if size(N)>1_500_000 else None); net(False); b=size(N); print("  cut at",a,b); net(True); slow(None)
    ok=confirm_until(lambda:code(N)==apps[N]["versionCode"],120); return ok and "continues from" in log(40)
def stopped():
    "force-stop in the middle, then opened again"
    assert fresh(); slow("8mbit"); assert tap("XQ55 News")
    wait(60,lambda:size(N)>1_500_000 or None); sh(f"am force-stop {S}"); b=size(N); print("  stopped at",b); time.sleep(3)
    offered=code(N); launch(); wait(40,lambda:"Install" in texts(ui()) or None); slow(None)
    assert tap("XQ55 News"); ok=confirm_until(lambda:code(N)==apps[N]["versionCode"],120); return ok and offered is None and "continues from" in log(40)
def killed():
    "Android ends the store in the background in the middle, then it is opened from its icon"
    assert fresh(); slow("8mbit"); assert tap("XQ55 News")
    wait(60,lambda:size(N)>1_000_000 or None); sh("input keyevent KEYCODE_HOME"); time.sleep(1); pid=sh(f"pidof {S}").strip(); sh(f"am kill {S}"); time.sleep(1); print("  pid",pid,"->",sh(f"pidof {S}").strip(),"at",size(N))
    slow(None); launch(); wait(40,lambda:"Install" in texts(ui()) or None)
    if card("XQ55 News","Install"): top(); tap("XQ55 News")
    return confirm_until(lambda:code(N)==apps[N]["versionCode"],120)
def damaged():
    "a complete file with the right size and wrong bytes, and one cut short, wait in the store"
    assert fresh(); a=apps[C]; f=f"cache/apks/{C}-{a['versionCode']}.apk"
    sh(f"run-as {S} mkdir -p cache/apks; run-as {S} dd if=/dev/urandom of={f} bs={a['size']} count=1"); print(" ",part(C))
    assert tap("XQ55 Click"); return confirm_until(lambda:code(C)==a["versionCode"],90) and "starting over" in log(40)
def free(): return int(sh("df -k /data | tail -1").split()[3])*1024
def full():
    "the storage fills up in the middle of a download"
    assert fresh(); slow("16mbit"); assert tap("XQ55 File Manager")
    wait(60,lambda:size(F)>4_000_000 or None); had=free(); sh(f"fallocate -l {max(had-3_000_000,1)} /data/local/tmp/fill",t=60); sh("dd if=/dev/zero of=/data/local/tmp/fill2 bs=1048576 count=200",t=60); print("  free",had,"->",free())
    said=wait(150,lambda:[t for t in texts(ui()) if "free space" in t or "failed" in t.lower()] or None); print("  store says",said)
    sh("rm -f /data/local/tmp/fill /data/local/tmp/fill2"); slow(None); time.sleep(2); none=code(F) is None; print("  free again",free())
    top(); ok=tap("XQ55 File Manager") and confirm_until(lambda:code(F)==apps[F]["versionCode"],180)
    return bool(said and "free space" in said[0] and none and ok)
def turned():
    "font 200%, turning and dark mode during a download, then a name for every button"
    assert fresh(); slow("8mbit"); assert tap("XQ55 News")
    sh("settings put system font_scale 2.0"); sh("cmd uimode night yes"); sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1"); time.sleep(4); x=ui(); print("  turned:",texts(x)); slow(None)
    sh("settings put system user_rotation 0"); ok=confirm_until(lambda:code(N)==apps[N]["versionCode"],120)
    launch(); time.sleep(3); x=ui(); print("  200%:",texts(x)); sh("settings put system font_scale 1.0; cmd uimode night no")
    return ok
def unnamed():
    "every place to tap has a name for a screen reader"
    import xml.etree.ElementTree as E; assert fresh(); seen=[]
    for k in range(6):
        x=ui(); bad=[n for n in E.fromstring(x[x.index("<?xml"):x.rindex(">")+1]).iter("node") if n.get("clickable")=="true" and n.get("package")==S and not any(m.get("text") or m.get("content-desc") for m in n.iter("node"))]
        seen.append([(n.get("bounds"),n.get("class"),[m.get("class") for m in n.iter("node")]) for n in bad]); print("  look",k,seen[-1])
        if bad: print("  around:",[(t,p) for t,p,_ in nodes(x)][:14])
        if k: swipe(.75,.6,500)
        time.sleep(1.5)
    return not any(seen)
def refused():
    "permission to install refused, later allowed, later taken away"
    assert fresh(); sh(f"appops set {S} REQUEST_INSTALL_PACKAGES deny"); time.sleep(2); launch(); time.sleep(5); assert tap("XQ55 Click"); time.sleep(4)
    pk=set(re.findall(r'package="([^"]+)"',ui())); print("  opened",pk); sh("input keyevent KEYCODE_BACK"); time.sleep(2); back=bool(card("XQ55 Click","Install"))
    sh(f"appops set {S} REQUEST_INSTALL_PACKAGES allow"); launch(); time.sleep(3); top(); ok=tap("XQ55 Click") and confirm_until(lambda:code(C)==apps[C]["versionCode"],90)
    return back and ok and S not in pk
def behind():
    "an app the store installed is open and updates by itself, and the person taps Install on another"
    assert fresh(); sh(f"am force-stop {S}"); print(" ",adb("install","-i",S,"-g","old-click.apk").strip(),"click",code(C)); adb("logcat","-c")
    sh(f"monkey -p {C} -c android.intent.category.LAUNCHER 1"); time.sleep(3); launch(); wait(40,lambda:"Install" in texts(ui()) or None); t=time.time()
    assert tap("XQ55 News"); ok=confirm_until(lambda:code(N)==apps[N]["versionCode"],90); print(f"  News after {time.time()-t:.0f}s, Click now",code(C))
    top(); own=code(C)==apps[C]["versionCode"] or (tap("XQ55 Click","Update") and confirm_until(lambda:code(C)==apps[C]["versionCode"],60)); return bool(ok and own)
def rebooted():
    "the check for updates is still planned after a restart"
    jobs=lambda:len(re.findall(r"JOB .*"+re.escape(S),sh("dumpsys jobscheduler")))
    a=jobs(); adb("reboot"); time.sleep(5); adb("wait-for-device",t=180); wait(180,lambda:sh("getprop sys.boot_completed").strip()=="1" or None); time.sleep(20); b=jobs(); print("  planned",a,"->",b); return a>0 and b>0
def itself():
    "the store 1.0.54 as published, open in front: does its own update close it?"
    adb("uninstall",S); print(" ",adb("install","-g","old-store.apk").strip()); sh(f"appops set {S} REQUEST_INSTALL_PACKAGES allow"); adb("logcat","-c"); launch(); time.sleep(5); pid=sh(f"pidof {S}").strip()
    gone=wait(90,lambda:sh(f"pidof {S}").strip()!=pid or None); time.sleep(3); print("  code",code(S),"pid",pid,"->",sh(f"pidof {S}").strip(),"screen",texts(ui())[:6]); return "closed in front" if gone else "stayed"
print(sh("getprop ro.build.version.release"),adb("install","-g","store.apk"),"index click",apps[C]["versionCode"],apps[C]["apkUrl"])
sh("settings put global window_animation_scale 0")
for f in (refused,behind,turned): scene(f)
slow(None); print("RESULT",json.dumps(res,indent=1))
