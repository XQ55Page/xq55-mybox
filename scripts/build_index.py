#!/usr/bin/env python3
"""Build repo/apps.json from this repository's GitHub Releases.

Every .apk attached to a (non-draft, non-prerelease) release becomes a store entry.
For each package only the highest versionCode is listed. The release notes become
the "what's new" text. An optional .png attached to the same release is used as the icon;
otherwise the icon is extracted from the APK.

Runs inside GitHub Actions (needs GITHUB_REPOSITORY and GITHUB_TOKEN).
"""
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
INDEX = os.path.join(ROOT, "repo", "apps.json")
ICONS = os.path.join(ROOT, "repo", "icons")
REPO = os.environ.get("GITHUB_REPOSITORY", "")
TOKEN = os.environ.get("GITHUB_TOKEN", "")
BRANCH = os.environ.get("STORE_BRANCH", "main")
API = os.environ.get("GITHUB_API_URL", "https://api.github.com")


def find_aapt2():
    if shutil.which("aapt2"):
        return "aapt2"
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    found = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2")))
    if not found:
        sys.exit("aapt2 not found: install Android build-tools")
    return found[-1]


AAPT2 = None

# "What's new" by release tag, {"en": ..., "ar": ...}: used instead of the release notes.
NOTES = {}
if os.path.exists(os.path.join(ROOT, "repo", "notes.json")):
    with open(os.path.join(ROOT, "repo", "notes.json"), encoding="utf-8") as f:
        NOTES = json.load(f)


def whats_new(rel):
    """The release notes in both languages; the Arabic ones follow "ما الجديد:"."""
    english, _, arabic = (rel.get("body") or "").partition("ما الجديد:")
    fixed = NOTES.get(rel["tag_name"], {})
    return {"changelog": (fixed.get("en") or english).strip(), "changelogAr": (fixed.get("ar") or arabic).strip()}


def api(path):
    req = urllib.request.Request(API + path, headers={
        "Accept": "application/vnd.github+json",
        **({"Authorization": f"Bearer {TOKEN}"} if TOKEN else {}),
    })
    with urllib.request.urlopen(req) as r:
        return json.load(r)


def download(url, dest):
    req = urllib.request.Request(url, headers={
        "Accept": "application/octet-stream",
        **({"Authorization": f"Bearer {TOKEN}"} if TOKEN else {}),
    })
    with urllib.request.urlopen(req) as r, open(dest, "wb") as f:
        shutil.copyfileobj(r, f)


# Permissions that need no explanation: they give the app nothing of the person's.
QUIET = {"ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_SPECIAL_USE",
         "FOREGROUND_SERVICE_DATA_SYNC", "WAKE_LOCK", "VIBRATE", "UPDATE_PACKAGES_WITHOUT_USER_ACTION"}
# Access the person turns on in the phone's settings: it belongs to a service, not to a permission line.
SPECIAL = {"BIND_ACCESSIBILITY_SERVICE", "BIND_NOTIFICATION_LISTENER_SERVICE", "BIND_DEVICE_ADMIN", "BIND_VPN_SERVICE"}


def permissions(apk):
    """Every permission the APK asks for, without the quiet ones."""
    asked = subprocess.run([AAPT2, "dump", "permissions", apk], capture_output=True, text=True).stdout
    found = set(re.findall(r"uses-permission(?:-sdk-23)?: name='(android\.permission\.\w+)'", asked))
    tree = subprocess.run([AAPT2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk], capture_output=True, text=True).stdout
    found |= {"android.permission." + p for p in SPECIAL if f'"android.permission.{p}"' in tree}
    return sorted(p for p in found if p.rsplit(".", 1)[1] not in QUIET)


def app_page(app, details):
    """What the app's own page in the store shows: features, permissions with their reason, pictures, article."""
    pkg, d = app["packageName"], details.get(app["packageName"], {})
    out = {"features": d.get("features", [])}
    if app.get("available", True):
        known, access = d.get("permissions", {}), []
        for p in app.get("permissions", []):
            if p not in known:  # never hidden: shown by its own name until repo/details.json explains it
                name = p.rsplit(".", 1)[1]
                print(f"::warning::{pkg} asks for {name}, which repo/details.json does not explain")
                access.append({"ar": f"صلاحية {name}", "en": f"Permission {name}"})
            elif known[p]:  # null: covered by another line
                access.append(known[p])
        out["access"] = access
    pictures = {}
    for lang in ("ar", "en"):
        files = sorted(glob.glob(os.path.join(ROOT, "repo", "pictures", f"{pkg}-{lang}-*.webp")))
        base = icon_url(pkg).rsplit("/icons/", 1)[0] + "/pictures/"
        pictures[lang] = [base + os.path.basename(f) + "?v=" + hashlib.sha256(open(f, "rb").read()).hexdigest()[:10] for f in files]
        if len(files) < 2:  # the owner's rule: two pictures for every app, in each language
            print(f"::warning::{pkg} has {len(files)} picture(s) in {lang}, not two")
    if any(pictures.values()):
        out["pictures"] = pictures
    if d.get("article"):
        out["article"] = d["article"]
    return out


def badging(apk):
    """Read package name, versions, label, minSdk and icon path from an APK."""
    global AAPT2
    AAPT2 = AAPT2 or find_aapt2()
    out = subprocess.run([AAPT2, "dump", "badging", apk], capture_output=True, text=True).stdout
    info = {}
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
    if not m:
        raise ValueError("not a valid APK")
    info["packageName"], info["versionCode"], info["versionName"] = m.group(1), int(m.group(2)), m.group(3)
    m = re.search(r"^application-label:'([^']*)'", out, re.M)
    info["name"] = m.group(1) if m else info["packageName"]
    m = re.search(r"^(?:minSdkVersion|sdkVersion):'(\d+)'", out, re.M)
    info["minSdk"] = int(m.group(1)) if m else 1
    info["permissions"] = permissions(apk)
    # Highest-density PNG icon, if the APK has one (adaptive XML icons are skipped).
    icons = re.findall(r"^application-icon-(\d+):'([^']+)'", out, re.M)
    pngs = [(int(d), p) for d, p in icons if p.endswith(".png")]
    info["_iconPath"] = max(pngs)[1] if pngs else None
    return info


def extract_icon(apk, inner, dest):
    try:
        with zipfile.ZipFile(apk) as z, open(dest, "wb") as f:
            f.write(z.read(inner))
        return True
    except Exception:
        return False


def icon_url(package):
    """Icons are served from GitHub Pages, which caches them; pages.yml copies repo/icons there."""
    owner, name = REPO.split("/")
    return f"https://{owner.lower()}.github.io/{name}/icons/{package}.png"


def main():
    if not REPO:
        sys.exit("GITHUB_REPOSITORY is not set")
    old = {}
    if os.path.exists(INDEX):
        with open(INDEX, encoding="utf-8") as f:
            for a in json.load(f).get("apps", []):
                old[a.get("assetId")] = a

    releases, page = [], 1
    while True:
        batch = api(f"/repos/{REPO}/releases?per_page=100&page={page}")
        releases += batch
        if len(batch) < 100:
            break
        page += 1

    best = {}  # packageName -> entry
    os.makedirs(ICONS, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        for rel in releases:
            if rel.get("draft") or rel.get("prerelease"):
                continue
            pngs = [a for a in rel["assets"] if a["name"].lower().endswith(".png")]
            for asset in rel["assets"]:
                if not asset["name"].lower().endswith(".apk"):
                    continue
                cached = old.get(asset["id"])
                apk = None
                if cached and cached.get("size") == asset["size"] and "permissions" in cached:
                    entry = dict(cached)
                else:
                    apk = os.path.join(tmp, f"{asset['id']}.apk")
                    print(f"Reading {asset['name']} from release {rel['tag_name']}")
                    download(asset["url"], apk)
                    try:
                        entry = badging(apk)
                    except ValueError as e:
                        print(f"  skipped: {e}")
                        continue
                entry.update({
                    "assetId": asset["id"],
                    "apkUrl": asset["browser_download_url"],
                    "size": asset["size"],
                    # GitHub's own checksum of the file: the store refuses a download that differs.
                    "sha256": (asset.get("digest") or "").removeprefix("sha256:") or None,
                    **whats_new(rel),
                    "updatedAt": rel.get("published_at") or rel.get("created_at"),
                    "release": rel["tag_name"],
                })
                prev = best.get(entry["packageName"])
                if prev and prev["versionCode"] >= entry["versionCode"]:
                    continue
                # Icon: a PNG attached to the release wins; else the one inside the APK.
                icon_file = os.path.join(ICONS, entry["packageName"] + ".png")
                if pngs:
                    download(pngs[0]["url"], icon_file)
                    entry["iconUrl"] = icon_url(entry['packageName'])
                elif apk and entry.get("_iconPath") and extract_icon(apk, entry["_iconPath"], icon_file):
                    entry["iconUrl"] = icon_url(entry['packageName'])
                elif not os.path.exists(icon_file):
                    entry.pop("iconUrl", None)
                best[entry["packageName"]] = entry

    # Full app names (the README title); the short name is only the launcher label.
    names = {}
    names_file = os.path.join(ROOT, "repo", "names.json")
    if os.path.exists(names_file):
        with open(names_file, encoding="utf-8") as f:
            names = json.load(f)
    with open(os.path.join(ROOT, "README.md"), encoding="utf-8") as f:
        store_title = next((l.lstrip("#").strip() for l in f if l.startswith("#")), None)
    if store_title:
        names["com.xq55.mybox"] = store_title

    apps = []
    # List only packages the store still builds: an app that changed its package name
    # (com.mystore.app -> com.xq55.mybox, com.xq55.home -> com.xq55.launcher, ...)
    # keeps its old releases, but those are no longer offered.
    state_file = os.path.join(ROOT, "repo", "sources-state.json")
    if os.path.exists(state_file):
        with open(state_file, encoding="utf-8") as f:
            current = {v["package"] for v in json.load(f).values() if v.get("package")}
        current.add("com.xq55.mybox")
        for pkg in [p for p in best if p not in current]:
            print(f"Dropping {pkg}: no source builds it any more")
            del best[pkg]
    def load(name, default):
        path = os.path.join(ROOT, "repo", name)
        if not os.path.exists(path):
            return default
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    # Apps shown as "Soon" before their first release: nothing of theirs is public yet. The store
    # needs an https address for every app, so theirs is the page of the releases.
    announced = {p: a for p, a in load("announced.json", {}).items() if p not in best}
    for pkg, a in announced.items():
        best[pkg] = {"packageName": pkg, **a, "name": pkg, "apkUrl": f"https://github.com/{REPO}/releases", "size": 0}
    # A half-line description in Arabic and English, and apps that are not ready yet.
    about = load("about.json", {})
    soon = set(load("coming-soon.json", [])) | set(announced)
    beta = set(load("beta.json", []))
    details = load("details.json", {})
    for e in best.values():
        e["name"] = names.get(e["packageName"], e["name"])
        a = about.get(e["packageName"], {})
        e["about"] = {"ar": a.get("ar", ""), "en": a.get("en", "")}
        if e["packageName"] in soon:
            e["available"] = False
        else:
            e.pop("available", None)
        if e["packageName"] in beta:
            e["beta"] = True
        else:
            e.pop("beta", None)
        e.pop("_iconPath", None)
        # A committed icon in repo/icons wins; the version in the URL refreshes phone caches.
        icon = os.path.join(ICONS, e["packageName"] + ".png")
        if os.path.exists(icon):
            v = hashlib.sha256(open(icon, "rb").read()).hexdigest()[:10]
            e["iconUrl"] = icon_url(e['packageName']) + f"?v={v}"
        e["page"] = app_page(e, details)
        apps.append(e)
    apps.sort(key=lambda a: a["name"].lower())

    data = {"repo": REPO, "apps": apps}
    if os.path.exists(INDEX):
        with open(INDEX, encoding="utf-8") as f:
            prev = json.load(f)
        if prev.get("apps") == apps:
            print("Index unchanged.")
            return
    data["generatedAt"] = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    with open(INDEX, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(f"Wrote {len(apps)} app(s) to repo/apps.json")


if __name__ == "__main__":
    main()
