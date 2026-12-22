"""Keeps the two newest releases of every app the store still lists and deletes the rest.

Releases of old package names that no source builds any more are deleted too.
The release the store list points to is never deleted.
Usage: GH_TOKEN=... python3 scripts/prune_releases.py [--dry-run]
"""
import collections, json, os, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEEP = 2
REPO = os.environ.get("GITHUB_REPOSITORY", "XQ55Page/xq55-mybox")
dry = "--dry-run" in sys.argv

def gh(*args):
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True).stdout

with open(os.path.join(ROOT, "sources.json"), encoding="utf-8") as f:
    current = {"store"} | {s["repo"].split("/")[1] for s in json.load(f)}
with open(os.path.join(ROOT, "repo", "apps.json"), encoding="utf-8") as f:
    data = json.load(f)
listed = {a.get("release") for a in (data["apps"] if isinstance(data, dict) else data)}

releases = json.loads(gh("api", f"repos/{REPO}/releases", "--paginate", "--jq",
                         "[.[] | {tag: .tag_name, at: .created_at}]").replace("]\n[", ","))
groups = collections.defaultdict(list)
for r in releases:
    groups[r["tag"].split("-v")[0]].append(r)

doomed = []
for name, rs in groups.items():
    rs.sort(key=lambda r: r["at"], reverse=True)
    keep = KEEP if name in current else 0
    doomed += [r["tag"] for r in rs[keep:] if r["tag"] not in listed]

print(f"{len(releases)} releases, deleting {len(doomed)}")
for tag in doomed:
    print("delete", tag)
    if not dry:
        gh("release", "delete", tag, "--repo", REPO, "--cleanup-tag", "--yes")
