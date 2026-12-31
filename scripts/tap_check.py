import re,subprocess,time,json,sys,threading
S="com.xq55.mybox"; C="com.xq55.click"; L="com.xq55.launcher"
def adb(*a):
    r=subprocess.run(["adb",*a],capture_output=True,text=True); return r.stdout+r.stderr
sh=lambda *a: adb("shell",*a)
def code(p):
    m=re.search(r"versionCode=(\d+)",sh("dumpsys","package",p)); return int(m.group(1)) if m else None
new={a["packageName"]:a["versionCode"] for a in json.load(open("repo/apps.json"))["apps"]}
def ui():
    sh("rm","-f","/sdcard/u.xml"); sh("uiautomator","dump","/sdcard/u.xml"); return sh("cat","/sdcard/u.xml")
def nodes(x):
    for n in re.findall(r"<node [^>]*>",x):
        t=re.search(r'text="([^"]*)"',n)[1]; d=re.search(r'content-desc="([^"]*)"',n)[1]; b=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()))
        yield t or d,((b[0]+b[2])//2,(b[1]+b[3])//2),n
def tap(names,x=None,times=1):
    for t,(a,b),n in nodes(x or ui()):
        if t in names:
            if times==2: sh(f"input tap {a} {b}; input tap {a} {b}")
            else: sh("input","tap",str(a),str(b))
            return t
def texts(x): return [t for t,_,_ in nodes(x) if t][:40]
def wait(t,test):
    end=time.time()+t
    while time.time()<end:
        r=test()
        if r: return r
        time.sleep(.5)
def log(): print("\n".join(l for l in adb("logcat","-d","-v","time").splitlines() if re.search("XQ55Store",l))[-3500:],flush=True)
print(sh("getprop","ro.build.version.release"),adb("install","-g","store.apk"),"store code",code(S),"listed",new[S])
def fresh(apps,allowed=True):
    for p,f in ((C,"old.apk"),(L,"old2.apk")):
        adb("uninstall",p)
        if p in apps: print(adb("install","-g",f).strip())
    sh("pm","clear",S); sh("appops","set",S,"REQUEST_INSTALL_PACKAGES","allow" if allowed else "default"); sh("pm","grant",S,"android.permission.POST_NOTIFICATIONS")
    adb("logcat","-c"); sh("monkey","-p",S,"-c","android.intent.category.LAUNCHER","1")
def confirm_until(done,t=100):
    """Answers the system's confirmations only; never taps Update again."""
    end=time.time()+t; n=0
    while time.time()<end:
        if done(): return n
        x=ui()
        if "packageinstaller" in x and tap({"Update","Install","UPDATE","INSTALL"},x): n+=1; time.sleep(1)
    print("not done, screen:",texts(ui())); return None
res={}
def click_update():
    """The Update button on Click's own card, or None while it shows something else."""
    on=False
    for t,p,_ in nodes(ui()):
        if t=="XQ55 Click": on=True
        elif t.startswith("XQ55 "): on=False
        elif on and t=="Update": return p
def one(name,delay,times=1):
    fresh([C]); 
    x=wait(40,lambda:(lambda u:u if any(t=="Update" for t,_,_ in nodes(u)) else None)(ui()))
    if not x: print("no Update button",texts(ui())); res[name]=False; return
    time.sleep(delay)
    p=wait(40,click_update)
    if not p: print("no Update for Click",texts(ui())); res[name]=False; return
    a,b=p; sh(f"input tap {a} {b}"+(f"; input tap {a} {b}" if times==2 else ""))
    n=confirm_until(lambda:code(C)==new[C]); res[name]=n is not None; print(name,"confirmations",n); log()
one("1 one tap at once",0); one("2 one tap after 3 s",3); one("3 double tap",1,2)
# 4: tapped before installing is allowed; goes on by itself after the switch
fresh([C],False)
p=wait(40,click_update)
if p:
    sh("input","tap",str(p[0]),str(p[1])); time.sleep(3); print("settings:",texts(ui())[:12])
    tap({"Allow from this source"}); time.sleep(2); sh("input","keyevent","KEYCODE_BACK")
    res["4 goes on after allowing"]=confirm_until(lambda:code(C)==new[C]) is not None
else: res["4 goes on after allowing"]=False
log()
# 5: Update all with the store's own update among them (it ends in a refusal: this build has a test key)
fresh([C,L]); wait(40,lambda:"Update all" in ui()); print(texts(ui()))
print("tapped",[t for t,_,_ in nodes(ui()) if t.startswith("Update all")]); x=ui(); tap({t for t,_,_ in nodes(x) if t.startswith("Update all")},x)
prog=[]; stop=[0]
def sample():
    while not stop[0]: prog.append(re.findall(r"\S*rogress=\S+|m(?:Sealed|Committed)\S*=\S+|appPackageName=\S+",sh("dumpsys","package","installs").split("Historical")[0]))
threading.Thread(target=sample,daemon=True).start()
n=confirm_until(lambda:code(C)==new[C] and code(L)==new[L]); time.sleep(12); stop[0]=1
print("progress seen",[p for i,p in enumerate(prog) if i==0 or p!=prog[i-1]])
raw=adb("logcat","-d","-v","time"); ls=[l for l in raw.splitlines() if "XQ55Store" in l]
ls=[l for l in ls if "byUser=true" in l or "install status 0" in l]; own=[i for i,l in enumerate(ls) if S in l]; oth=[i for i,l in enumerate(ls) if C in l or L in l]; print("order:",[re.search(r"com\.xq55\.\w+",l)[0] for l in ls])
res["5 all others updated"]=n is not None
if code(S)<new[S]: res["6 the store's own turn is last"]=bool(own) and bool(oth) and min(own)>max(oth)
log(); print(texts(ui()))
print(json.dumps(res,indent=1)); sys.exit(0 if all(res.values()) else 1)
