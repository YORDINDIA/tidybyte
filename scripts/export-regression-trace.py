#!/usr/bin/env python3
"""Export the public inline-review trace through PR 64. Requires authenticated gh."""
import argparse
import csv
import json
import re
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

REPO = "YORDINDIA/tidybyte"
base = f"https://github.com/{REPO}"
words = re.compile(r"\b(fixed|resolved|addressed|corrected)\b", re.I)
commit = re.compile(r"(?<!\w)[0-9a-f]{7,40}(?!\w)", re.I)
# These named commits are explicitly described as history or a failing revision.
historical = {4099855368: "bfbac42", 4307451554: "806cdd2",
              4307455971: "1703d91", 4817435525: "db9db1b"}


def api(path, query, paginate=False):
    options = ["--paginate"] if paginate else []
    result = subprocess.check_output(["gh", "api", *options, f"repos/{REPO}/{path}", "--jq", query], text=True)
    return [json.loads(line) for line in result.splitlines()]


def heading(comment):
    body = re.sub(r"<!--[\s\S]*?-->", "", comment["body"]).strip()
    first = body.split("\n\n")[0]
    author = comment["login"]
    if author == "cubic-dev-ai[bot]":
        # This reviewer writes its finding as prose and provides no separate heading.
        return first, "Opening paragraph"
    if author == "chatgpt-codex-connector[bot]":
        return first.split("</sub></sub>", 1)[1].removesuffix("**").strip(), "Heading"
    if author == "wellmerged[bot]" and "confidence" not in first.lower():
        return first.split(" · ", 2)[-1], "Heading"
    for text in re.findall(r"^\*\*(.+?)\*\*\s*$", body, re.M):
        if "<picture>" not in text and "confidence" not in text.lower():
            return text, "Heading"
    return first, "Opening paragraph"


def load_property_links():
    root = Path(__file__).resolve().parents[1]
    links = {}
    with (root / "docs/review-properties.tsv").open(encoding="utf-8", newline="") as table:
        for row in csv.DictReader(table, delimiter="\t"):
            source = root / row["Test file"]
            if row["Test name"] not in source.read_text(encoding="utf-8"):
                raise ValueError(f"Missing regression assertion {row['Test name']} in {source}")
            for discussion in row["Parent discussion IDs"].split():
                links.setdefault(int(discussion), []).append({
                    "file": row["Test file"], "test": row["Test name"],
                    "evidence": row["Evidence"], "scope": row["Scope and witness"],
                })
    return links


def load_dispositions():
    path = Path(__file__).resolve().parents[1] / "docs/review-dispositions.tsv"
    result = {}
    with path.open(encoding="utf-8", newline="") as table:
        for row in csv.DictReader(table, delimiter="\t"):
            for value in row["GitHub IDs"].split():
                key = (int(row["PR"]), row["Subject"], int(value))
                if key in result:
                    raise ValueError(f"Duplicate review disposition: {key}")
                result[key] = row["Disposition"]
    return result


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--keyword-only", action="store_true",
                    help="Limit the export to the original fixed/resolved/addressed/corrected search.")
options = parser.parse_args()
property_links = load_property_links()
dispositions = load_dispositions()
comments = api("pulls/comments?per_page=100", ".[] | {id,pr:.pull_request_url,reply:.in_reply_to_id,url:.html_url,login:.user.login,path,body,created_at}", True)
titles = {r["number"]: r["title"] for r in api("pulls?state=closed&per_page=100", ".[] | {number,title}", True)}
by_id = {r["id"]: r for r in comments}
rows = [r for r in comments if int(r["pr"].split("/")[-1]) <= 64 and r["login"] == "saksham1991999" and r["reply"]]
if missing := property_links.keys() - {r["reply"] for r in rows}:
    raise ValueError(f"Unknown historical review discussions: {sorted(missing)}")
known = {(int(r["pr"].split("/")[-1]), subject, r[field])
         for r in rows for subject, field in [("reply", "id"), ("discussion", "reply")]}
if missing := dispositions.keys() - known:
    raise ValueError(f"Unknown GitHub IDs in the disposition table: {sorted(missing)}")
if options.keyword_only:
    rows = [r for r in rows if words.search(r["body"])]
mentions = {r["id"]: list(dict.fromkeys(h.lower() for h in commit.findall(r["body"]) if not (h.isdecimal() and int(h) in by_id))) for r in rows}


def test_source(path):
    # Test sources and dedicated executable integration checks present in these
    # diffs. An implementation, translation, fixture or CI edit alone is not a test.
    name = path.rsplit("/", 1)[-1]
    return (name.endswith(("Tests.swift", "Test.swift"))
            or bool(re.search(r"\.(?:spec|test)\.[cm]?[jt]sx?$", name))
            or (name.startswith("test_") and name.endswith(".py"))
            or path in {"macos/Scripts/mcp-e2e.py", "website/scripts/seo-audit.mjs"})


def resolve(abbreviation):
    pages = api(f"commits/{abbreviation}?per_page=100",
                "{sha,html_url,files:[.files[]|{filename,status,previous_filename}]}", True)
    sha = pages[0]["sha"]
    assert sha.startswith(abbreviation) and all(page["sha"] == sha and
        page["html_url"] == f"{base}/commit/{sha}" for page in pages)
    files = [f for page in pages for f in page["files"]]
    if len(files) >= 3000 or len({f["filename"] for f in files}) != len(files):
        raise ValueError(f"File diff may be truncated or duplicated for {sha}")
    paths = sorted(f["filename"] for f in files if test_source(f["filename"]))
    return abbreviation, sha, paths


with ThreadPoolExecutor(max_workers=4) as pool:
    commits = list(pool.map(resolve, sorted({h for hashes in mentions.values() for h in hashes})))
full = {short: sha for short, sha, _ in commits}
test_files = {sha: paths for _, sha, paths in commits}
writer = csv.writer(sys.stdout, lineterminator="\r\n")
writer.writerow(["PR", "PR title", "PR URL", "Repository path at review", "Reviewer", "Parent comment ID",
                 "Review heading or opening paragraph", "Source of review label", "Parent comment URL",
                 "Reply ID", "Maintainer", "Replied at (UTC)", "Matched words", "Maintainer reply (verbatim)",
                 "Reply URL", "Commits cited for this change", "Cited commit URLs", "Other historical commit cited in reply",
                 "Candidate test files changed by cited commit (JSON, individual reply coverage unverified)",
                 "Verified regression assertions (JSON)", "Discussion disposition", "Reply disposition"])
for r in sorted(rows, key=lambda x: (int(x["pr"].split("/")[-1]), x["created_at"], x["id"])):
    number = int(r["pr"].split("/")[-1])
    parent = by_id[r["reply"]]
    pr_url = f"{base}/pull/{number}"
    assert parent["pr"] == r["pr"]
    assert all(a["url"] == f"{pr_url}#discussion_r{a['id']}" for a in (parent, r))
    fixes = [full[h] for h in mentions[r["id"]] if h != historical.get(r["id"])]
    other = historical.get(r["id"])
    writer.writerow([number, titles[number], pr_url, parent["path"], parent["login"], parent["id"],
                     *heading(parent), parent["url"], r["id"], r["login"], r["created_at"],
                     ", ".join(dict.fromkeys(w.lower() for w in words.findall(r["body"]))), r["body"], r["url"],
                     "; ".join(fixes), "; ".join(f"{base}/commit/{sha}" for sha in fixes), full[other] if other else "",
                     json.dumps({sha: test_files[sha] for sha in fixes}, ensure_ascii=False) if fixes else "",
                     json.dumps(property_links.get(parent["id"], []), ensure_ascii=False),
                     dispositions.get((number, "discussion", parent["id"]), ""),
                     dispositions.get((number, "reply", r["id"]), "")])
exported_parents = {r["reply"] for r in rows}
print(f"{len(rows)} replies and {len(exported_parents)} discussions, "
      f"{len(property_links.keys() & exported_parents)} discussions linked to specific regression assertions",
      file=sys.stderr)
