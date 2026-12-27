#!/usr/bin/env python3
"""Keeps the download count of every release, also after the release is deleted.

GitHub counts the downloads of each file, and the count goes away with its release. This runs before
old releases are deleted and writes stats/downloads.json (last count of every release, and each app's
total per day) and stats/README.md, the same as a table. It keeps numbers only, nothing about people.
Files are written once a day and whenever the list of releases changes; --force writes them anyway."""
import datetime
import json
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(ROOT, "stats", "downloads.json")
TABLE = os.path.join(ROOT, "stats", "README.md")
REPO = os.environ.get("GITHUB_REPOSITORY", "XQ55Page/xq55-mybox")


def update(data, releases, today):
    """Adds what GitHub shows now to [data]; a count never goes down and a deleted release stays."""
    for tag, count in releases.items():
        app = tag.split("-v")[0]
        old = data["releases"].get(tag, {"count": 0})
        data["releases"][tag] = {"app": app, "count": max(count, old["count"])}
    totals = {}
    for r in data["releases"].values():
        totals[r["app"]] = totals.get(r["app"], 0) + r["count"]
    data["days"][today] = dict(sorted(totals.items()))
    return data


def table(data, live, names):
    days = sorted(data["days"])
    now = data["days"][days[-1]]

    def since(app, n):
        """Downloads after the last record that is at least [n] days old; "-" when there is none."""
        limit = str(datetime.date.fromisoformat(days[-1]) - datetime.timedelta(days=n))
        old = [d for d in days if d <= limit]
        return now[app] - data["days"][old[-1]].get(app, 0) if old else "-"

    out = ["# تحميلات تطبيقات XQ55", "", f"آخر تسجيل: {days[-1]}، وأول تسجيل: {days[0]}", "",
           "| التطبيق | المجموع | آخر يوم | آخر 7 أيام | آخر 30 يوما | آخر إصدار |", "|---|---|---|---|---|---|"]
    for app in sorted(now, key=lambda a: -now[a]):
        tags = [t for t in live if t.split("-v")[0] == app]  # newest first
        last = f"{tags[0].split('-v')[1].split('-')[0]}: {live[tags[0]]}" if tags else "-"
        out.append(f"| {names.get(app, app)} | {now[app]} | {since(app, 1)} | {since(app, 7)} | {since(app, 30)} | {last} |")
    old = [[since(a, n) for a in now] for n in (1, 7, 30)]
    sums = [sum(c) if "-" not in c else "-" for c in old]
    out += [f"| **الكل** | **{sum(now.values())}** | {sums[0]} | {sums[1]} | {sums[2]} | |", "",
            "- الرقم عدد تنزيلات لا عدد مستخدمين، فكل تحديث على جهاز واحد يُحسب تنزيلا، والفحوص الآلية تُحسب أيضا.",
            "- لا يشمل تنزيل المتجر من زر الموقع، ولا الإصدارات المحذوفة قبل أول تسجيل.", ""]
    return "\n".join(out)


def main():
    out = subprocess.run(["gh", "api", f"repos/{REPO}/releases?per_page=100", "--paginate", "--jq",
                          '.[] | select(.draft | not) | [.tag_name, .created_at, ([.assets[].download_count] | add // 0)] | @json'],
                         check=True, capture_output=True, text=True).stdout
    rows = sorted((json.loads(l) for l in out.splitlines()), key=lambda r: r[1], reverse=True)
    live = {tag: count for tag, _, count in rows}
    if not live:
        sys.exit("GitHub returned no releases; nothing written")
    data = {"releases": {}, "days": {}}
    if os.path.exists(DATA):
        with open(DATA, encoding="utf-8") as f:
            data = json.load(f)
    today = str(datetime.datetime.now(datetime.timezone.utc).date())
    if today in data["days"] and live.keys() <= data["releases"].keys() and "--force" not in sys.argv:
        print("Already counted today, no new release")
        return
    update(data, live, today)
    with open(os.path.join(ROOT, "repo", "names.json"), encoding="utf-8") as f:
        by_package = json.load(f)
    names = {p.replace("com.", "").replace(".", "-"): n for p, n in by_package.items()} | {"store": "XQ55 My Box"}
    os.makedirs(os.path.dirname(DATA), exist_ok=True)
    with open(DATA, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    with open(TABLE, "w", encoding="utf-8") as f:
        f.write(table(data, live, names))
    print(f"Counted {len(live)} releases, total {sum(data['days'][today].values())}")


if __name__ == "__main__":
    main()
