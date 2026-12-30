#!/usr/bin/env python3
"""Build the apps listed in sources.json and publish new versions as store releases.

For each source repository: if its newest commit has not been seen yet, clone it,
build an APK and sign it with the store key. A versionCode higher than the one in the store
goes to PENDING_DIR; smoke_check.py opens it on an emulator, and then `sync_apps.py --publish`
releases the ones that opened. State is kept in repo/sources-state.json.

Env: APPS_TOKEN (read access to the app repositories), GH_TOKEN (to create releases),
ANDROID_HOME, STORE_KEYSTORE_FILE/PASSWORD, STORE_KEY_ALIAS/PASSWORD.
--dry-run builds and signs but publishes nothing and keeps the state unchanged.
ONLY=<repo name> builds that app alone, even when it has nothing new (for testing the check).
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
STATE = os.path.join(ROOT, "repo", "sources-state.json")
INDEX = os.path.join(ROOT, "repo", "apps.json")
NAMES = os.path.join(ROOT, "repo", "names.json")
# Version of the store's build code (scripts/ and builders/), to retry failed builds after a fix.
STORE_REV = subprocess.run(["git", "log", "-1", "--format=%H", "--", "scripts", "builders", "sources.json"],
                           cwd=ROOT, capture_output=True, text=True).stdout.strip()
DRY = "--dry-run" in sys.argv
ONLY = os.environ.get("ONLY")
PENDING_DIR = os.environ.get("PENDING_DIR") or os.path.join(ROOT, "pending")


def sh(cmd, cwd=None, check=True):
    shown = cmd if isinstance(cmd, str) else " ".join(cmd)
    print("+", re.sub(r"x-access-token:[^@]+@", "", shown), flush=True)
    r = subprocess.run(cmd, cwd=cwd, shell=isinstance(cmd, str), capture_output=True, text=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"{shown.split()[0]} failed: {(r.stderr or r.stdout).strip()[-3000:]}")
    return r


def build_tools():
    sdk = os.environ["ANDROID_HOME"]
    return sorted(glob.glob(f"{sdk}/build-tools/*"), key=lambda p: [int(x) for x in re.findall(r"\d+", os.path.basename(p))])[-1]


def clone_url(repo):
    tok = os.environ.get("APPS_TOKEN")
    return f"https://x-access-token:{tok}@github.com/{repo}" if tok else f"https://github.com/{repo}"


def token_check(repo):
    """Explain why the token cannot read a repository, without showing the token."""
    import urllib.request, urllib.error
    tok = (os.environ.get("APPS_TOKEN") or "")
    kind = "fine-grained" if tok.startswith("github_pat_") else "classic" if tok.startswith("ghp_") else "unknown format"
    notes = [f"type={kind}", f"length={len(tok)}", f"has_spaces={tok != tok.strip()}"]
    for path in ("/user", f"/repos/{repo}", f"/repos/{repo}/contents"):
        req = urllib.request.Request("https://api.github.com" + path,
                                     headers={"Authorization": f"Bearer {tok.strip()}"})
        try:
            with urllib.request.urlopen(req) as r:
                notes.append(f"{path}={r.status}")
        except urllib.error.HTTPError as e:
            notes.append(f"{path}={e.code}({e.headers.get('X-Accepted-GitHub-Permissions', '')})")
    return " ".join(notes)


def head_sha(repo):
    # Run outside the store checkout, whose git config carries the store's own token.
    out = sh(["git", "ls-remote", clone_url(repo), "HEAD"], cwd=tempfile.gettempdir()).stdout.split()
    return out[0] if out else None


def build(src, work, kind, prep):
    if prep:
        sh([os.path.join(ROOT, prep), src])
    raw = os.path.join(work, "raw.apk")
    if kind == "plain":
        r = sh([os.path.join(ROOT, "builders", "plain.sh"), src, raw], check=False)
    else:
        gradle = "./gradlew" if os.path.exists(os.path.join(src, "gradlew")) else "gradle"
        if gradle == "./gradlew":
            os.chmod(os.path.join(src, "gradlew"), 0o755)
        r = sh([gradle, "assembleRelease", "--no-daemon", "-q"], cwd=src, check=False)
        apks = glob.glob(os.path.join(src, "*", "build", "outputs", "apk", "release", "*.apk"))
        if r.returncode == 0 and apks:
            shutil.copy(apks[0], raw)
    if r.returncode != 0 or not os.path.exists(raw):
        raise RuntimeError((r.stdout + r.stderr)[-3000:])
    signed = os.path.join(work, "signed.apk")
    bt = build_tools()
    sh([f"{bt}/apksigner", "sign", "--ks", os.environ["STORE_KEYSTORE_FILE"],
        "--ks-pass", "env:STORE_KEYSTORE_PASSWORD", "--ks-key-alias", os.environ["STORE_KEY_ALIAS"],
        "--key-pass", "env:STORE_KEY_PASSWORD", "--out", signed, raw])
    sh([f"{bt}/apksigner", "verify", signed])
    badge = sh([f"{bt}/aapt2", "dump", "badging", signed]).stdout
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badge)
    label = re.search(r"^application-label:'([^']*)'", badge, re.M)
    return signed, m.group(1), int(m.group(2)), m.group(3), (label.group(1) if label else m.group(1))


def readme_title(src):
    """The app's full name: the first heading of its README."""
    for f in ("README.md", "readme.md", "README"):
        p = os.path.join(src, f)
        if os.path.exists(p):
            with open(p, encoding="utf-8") as fh:
                for line in fh:
                    if line.startswith("#"):
                        return line.lstrip("#").strip()
    return None


def whats_new(commits, vname):
    """Release notes from the newest commit that names this version (a later one may be about
    tests only): its first line in English, and its Arabic line, "ما الجديد: ...", when it has one."""
    found = []
    for message in commits:
        lines = [x.strip() for x in message.strip().splitlines()]
        if not lines:
            continue
        subject = re.sub(r"\s*\[skip ci\]", "", lines[0])
        arabic = next((x for x in lines[1:] if re.match(r"ما الجديد:\s*\S", x)), None)
        found.append((subject, arabic))
    named = [x for x in found if re.search(rf"(?<![\d.]){re.escape(vname)}(?!\.?\d)", x[0])]
    subject, arabic = (named or found or [(vname, None)])[0]
    return (subject or vname) + (f"\n\n{arabic}" if arabic else "")


def published_versions():
    if not os.path.exists(INDEX):
        return {}
    with open(INDEX, encoding="utf-8") as f:
        # Only what has a file: an app that was announced as "Soon" is listed with no release behind it.
        return {a["packageName"]: a["versionCode"] for a in json.load(f).get("apps", []) if a.get("assetId")}


def write_json(path, data, **kw):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2, **kw)
        f.write("\n")


def publish():
    """Release what opened on the emulator; an app that crashed waits for its next commit."""
    def load(path):
        if not os.path.exists(path):
            return {}
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    pending = load(os.path.join(PENDING_DIR, "pending.json")) or []
    results = load(os.path.join(PENDING_DIR, "results.json"))
    state, names, stopped = load(STATE), load(NAMES), []
    for p in pending:
        got = results.get(p["tag"], {"result": "not checked", "why": "the emulator did not finish"})
        print(f"{p['tag']}: {got['result']}: {got['why']}")
        if got["result"] != "ok":
            print(f"::error::{p['tag']} NOT PUBLISHED, {got['result']}: {' '.join(got['why'].split())[:400]}")
            stopped.append(p["tag"])
            if got["result"] == "crash":
                state[p["repo"]] = {**state.get(p["repo"], {}), "failedSha": p["sha"], "failedStoreRev": STORE_REV}
            continue
        if DRY:
            print("  would be published")
            continue
        apk, store = os.path.join(PENDING_DIR, p["file"]), ["--repo", os.environ["GITHUB_REPOSITORY"]]
        # An earlier run may have released it and then failed to save that: keep that release and go on.
        found = sh(["gh", "release", "view", p["tag"], *store, "--json", "assets"], check=False)
        if found.returncode != 0:
            sh(["gh", "release", "create", p["tag"], apk, *store, "--title", p["title"], "--notes", p["notes"]])
        elif any(a["name"] == p["file"] and a["state"] == "uploaded" for a in json.loads(found.stdout)["assets"]):
            print(f"  {p['tag']} is already released")
        else:
            sh(["gh", "release", "upload", p["tag"], apk, *store, "--clobber"])
        icon = os.path.join(PENDING_DIR, p["package"] + ".png")
        if os.path.exists(icon):
            shutil.copy(icon, os.path.join(ROOT, "repo", "icons"))
        if p["fullName"]:
            names[p["package"]] = p["fullName"]
        state[p["repo"]] = {"sha": p["sha"], "package": p["package"], "versionCode": p["versionCode"]}
        # Saved after each release, so a failure later on never publishes the same one twice.
        write_json(NAMES, names, ensure_ascii=False)
        write_json(STATE, state)
    if not DRY:
        write_json(STATE, state)
    if stopped:
        sys.exit(f"Not published: {', '.join(stopped)}")


def main():
    with open(os.path.join(ROOT, "sources.json"), encoding="utf-8") as f:
        sources = json.load(f)
    if ONLY:
        sources = [s for s in sources if s["repo"].endswith("/" + ONLY)]
    os.makedirs(PENDING_DIR, exist_ok=True)
    pending = []
    state = {}
    if os.path.exists(STATE):
        with open(STATE, encoding="utf-8") as f:
            state = json.load(f)
    published = published_versions()
    names = {}
    if os.path.exists(NAMES):
        with open(NAMES, encoding="utf-8") as f:
            names = json.load(f)
    failures = []

    for s in sources:
        repo = s["repo"]
        name = repo.split("/")[1]
        try:
            sha = head_sha(repo)
        except RuntimeError as e:
            print(f"::error::{repo}: cannot read the repository with APPS_READ_TOKEN: {e}")
            print("Token check: " + token_check(repo))
            failures.append(repo)
            continue
        prev = state.get(repo, {})
        # A failed build is retried when the app or the store's build code changes.
        failed_same = prev.get("failedSha") == sha and prev.get("failedStoreRev") == STORE_REV
        released = sha == prev.get("sha") and prev.get("package") in published
        if not DRY and (released or failed_same):
            print(f"{repo}: no new commits")
            continue
        print(f"== {repo} @ {sha[:7]}", flush=True)
        with tempfile.TemporaryDirectory() as work:
            src = os.path.join(work, "src")
            try:
                sh(["git", "clone", "-q", "--depth", "30", clone_url(repo), src], cwd=work)
            except RuntimeError as e:
                print(f"::error::{repo}: {e}")
                failures.append(repo)
                continue
            commits = sh(["git", "log", "-30", "--format=%B%x1e"], cwd=src).stdout.split("\x1e")
            full_name = readme_title(src)
            try:
                apk, pkg, code, vname, label = build(src, work, s.get("build", "plain"), s.get("prep"))
            except Exception as e:
                print(f"::error::{repo} failed to build:\n{e}")
                failures.append(repo)
                state[repo] = {**prev, "failedSha": sha, "failedStoreRev": STORE_REV}
                continue
            print(f"{repo}: {pkg} {vname} ({code}), store has {published.get(pkg)}")
            # Draw the launcher icon from the app's own source, as the phone shows it.
            r = sh([sys.executable, os.path.join(ROOT, "scripts", "render_icon.py"), src,
                    os.path.join(PENDING_DIR, f"{pkg}.png"), "192"], check=False)
            if r.returncode != 0:
                print(f"::warning::{repo}: icon not drawn: {r.stderr.strip()[-500:]}")
            if code > published.get(pkg, -1) or ONLY:
                file = f"{name}-{vname}.apk"
                shutil.move(apk, os.path.join(PENDING_DIR, file))
                pending.append({"repo": repo, "sha": sha, "package": pkg, "versionCode": code, "file": file,
                                "tag": f"{name}-v{vname}-{code}", "title": f"{full_name or label} {vname}",
                                "notes": whats_new(commits, vname), "fullName": full_name})
                continue  # its state is written when it is published
            icon = os.path.join(PENDING_DIR, f"{pkg}.png")
            if os.path.exists(icon) and not DRY:
                shutil.copy(icon, os.path.join(ROOT, "repo", "icons"))
            if full_name:
                names[pkg] = full_name
            state[repo] = {"sha": sha, "package": pkg, "versionCode": code}

    write_json(os.path.join(PENDING_DIR, "pending.json"), pending, ensure_ascii=False)
    if pending and os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a") as f:
            f.write("pending=true\n")
    if not DRY:
        write_json(NAMES, names, ensure_ascii=False)
        write_json(STATE, state)
    if failures:
        sys.exit(f"Failed: {', '.join(failures)}")


if __name__ == "__main__":
    publish() if "--publish" in sys.argv else main()
