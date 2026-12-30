import re,subprocess,time,json,sys
S="com.xq55.mybox"; P="com.xq55.click"
def adb(*a):
    r=subprocess.run(["adb",*a],capture_output=True,text=True); return r.stdout+r.stderr
sh=lambda *a: adb("shell",*a)
def code(p):
    m=re.search(r"versionCode=(\d+)",sh("dumpsys","package",p)); return int(m.group(1)) if m else None
def pid(): return sh("pidof",P).strip()
def notes(): return re.findall(r"android\.title=String \((Update[^)]*)\)",sh("dumpsys","notification","--noredact"))
def openapp(p): sh("monkey","-p",p,"-c","android.intent.category.LAUNCHER","1")
print(sh("getprop","ro.build.version.release"), adb("install","-g","store.apk"))
new=max(a["versionCode"] for a in json.load(open("repo/apps.json"))["apps"] if a["packageName"]==P)
def start(front):
    """Older Click installed as by the store; a fresh store opened once, then [front] or home."""
    adb("uninstall",P); print(adb("install","-g","-i",S,"old.apk").strip())
    print(re.findall(r"installerPackageName=\S+",sh("dumpsys","package",P)))
    sh("pm","clear",S); sh("appops","set",S,"REQUEST_INSTALL_PACKAGES","allow"); sh("pm","grant",S,"android.permission.POST_NOTIFICATIONS")
    adb("logcat","-c"); openapp(S); time.sleep(1.5)
    if front: openapp(P)
    else: sh("input","keyevent","KEYCODE_HOME")
def log(): print("\n".join(l for l in adb("logcat","-d","-v","time").splitlines() if re.search("XQ55Store|WM-WorkerWrapper|InstallConstraint",l))[-2500:])
def wait(t,test):
    end=time.time()+t
    while time.time()<end:
        if test(): return True
        time.sleep(2)
    return False
res={}
start(False); res["1 unused app is updated"]=wait(100,lambda:code(P)==new); print(notes()); log()
start(True); time.sleep(5); a=pid(); time.sleep(85)
res["2 app in use is left alone"]=bool(a) and pid()==a and code(P)!=new; print(a,pid(),code(P),notes()); log()
start(True); time.sleep(12); a=pid(); early=code(P); sh("input","keyevent","KEYCODE_HOME")
res["3 updated once left"]=bool(a) and early!=new and wait(60,lambda:code(P)==new); print(a,early,code(P)); log()
sh("svc","wifi","disable"); time.sleep(15); print(re.findall(r"(?:Active default network|mActiveDefault).*",sh("dumpsys","connectivity"))[:2])
start(False); time.sleep(60); res["4 mobile data: only told"]=code(P)!=new and bool(notes()); print(code(P),notes()); log()
print(json.dumps(res,indent=1)); sys.exit(0 if all(res.values()) else 1)
