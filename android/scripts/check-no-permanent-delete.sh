#!/usr/bin/env bash
# SAFE-04: deletes go to the MediaStore trash only. Run it from any directory.
#
# Scans the Kotlin and Java files of every source set except the test sets. Fails on:
#   - MediaStore.createDeleteRequest, MediaStore.deleteContributedMedia, DocumentsContract.deleteDocument
#   - ContentResolver.delete, and .delete( on a MediaStore URI, a content:// URI, or a uri or null argument
#   - File.delete(), deleteRecursively() and Files.delete(...), unless the same statement names
#     filesDir or cacheDir (the app's own storage)
# A statement continues on the next line when that line starts with "." or "?.".
#
# An exception needs a line in scripts/permanent-delete-allowlist.txt:
#   <path from android/>:<text that the flagged statement contains>  # <reason>
# An entry with no reason, or an entry that matches nothing, fails the check.
#
# shortcut: text patterns, not type analysis. A delete through a variable that the patterns do not
# name (for example `cr.delete(row, where, args)`) passes; code review must catch it. Upgrade to a
# lint rule if that happens.
#
# Exit 0: clean. Exit 1: a permanent delete or a bad allowlist line (each is printed). Exit 2: tool error.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

allow=scripts/permanent-delete-allowlist.txt
[ -f "$allow" ] || { echo "check-no-permanent-delete: $allow not found" >&2; exit 2; }

out=$(find app/src -type f \( -name '*.kt' -o -name '*.java' \) ! -path 'app/src/test*' ! -path 'app/src/androidTest*' | sort | awk -v allow="$allow" '
  function trim(s) { sub(/^[[:space:]]+/, "", s); sub(/[[:space:]]+$/, "", s); return s }
  function check(file, n, s,   why, i) {
    if (s == "") return
    why = ""
    if (s ~ /createDeleteRequest|deleteContributedMedia|deleteDocument\(/) why = "permanent MediaStore or document delete"
    else if (s ~ /([Rr]esolver|ProviderClient)[)?!]*\.delete\(/ || s ~ /ContentResolver::delete/) why = "ContentResolver.delete"
    else if (s ~ /\.delete\(/ && s ~ /MediaStore|_CONTENT_URI|content:\/\/|\.delete\([^)]*([Uu]ri|URI|null)/) why = "delete on a content URI"
    else if (s ~ /\.delete\(\)|\.deleteRecursively\(\)|Files\.delete(IfExists)?\(/ && s !~ /[Ff]ilesDir|[Cc]acheDir/) why = "file delete outside filesDir or cacheDir"
    if (why == "") return
    for (i = 1; i <= na; i++) if (apath[i] == file && index(s, apat[i]) > 0) { used[i] = 1; return }
    print file ":" n ": " why ": " s
  }
  BEGIN {
    while ((r = (getline line < allow)) > 0) {
      ln++
      if (line ~ /^[[:space:]]*(#|$)/) continue
      c = index(line, ":"); h = index(line, "  #")
      pat = (c > 1 && h > c) ? trim(substr(line, c + 1, h - c - 1)) : ""
      if (pat == "" || trim(substr(line, h + 3)) == "") { print allow ":" ln ": write <path>:<pattern>  # <reason>: " line; continue }
      na++; apath[na] = substr(line, 1, c - 1); apat[na] = pat; aline[na] = ln
    }
    if (r < 0) { err = 1; exit 2 }
    close(allow)
  }
  {
    file = $0; n = 0; s = ""; start = 0
    while ((r = (getline line < file)) > 0) {
      n++
      t = trim(line)
      if (t ~ /^(\/\/|\*|\/\*)/) continue
      sub(/[[:space:]]\/\/.*$/, "", t)
      if (t ~ /^(\?|!!)?\./) { s = s t; continue }
      check(file, start, s); s = t; start = n
    }
    if (r < 0) { err = 1; exit 2 }
    close(file)
    check(file, start, s)
  }
  END {
    if (err) exit 2
    for (i = 1; i <= na; i++) if (!used[i]) print allow ":" aline[i] ": stale entry, it matches nothing: " apath[i] ":" apat[i]
  }') || { echo "check-no-permanent-delete: scan failed" >&2; exit 2; }

if [ -n "$out" ]; then
  printf '%s\n' "$out" | sed 's/^/PERMANENT DELETE: /'
  echo "check-no-permanent-delete: FAILED. Trash user media with createTrashRequest (SAFE-04)."
  echo "Only the app's own files may be in $allow, each with a reason."
  exit 1
fi
echo "check-no-permanent-delete: OK"
