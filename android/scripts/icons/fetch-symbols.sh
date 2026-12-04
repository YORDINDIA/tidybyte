#!/usr/bin/env bash
# Downloads Material Symbols Rounded (weight 400, 24 dp) as vector drawables. Run it from any directory.
#
#   scripts/icons/fetch-symbols.sh <name>...     for example: delete check_circle check_circle_fill1
#
# <name> is the symbol name; add _fill1 for the filled style. Writes app/src/main/res/drawable/ic_<name>.xml,
# drops android:tint (Compose tints icons) and marks directional icons autoMirrored for RTL (some upstream
# files already are).
# Exit 1 when a download does not return HTTP 200; nothing is written for that icon.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

[ $# -gt 0 ] || { echo "usage: scripts/icons/fetch-symbols.sh <name>..." >&2; exit 2; }

# Icons that point along the reading direction, so they flip in RTL.
mirrored=" arrow_back arrow_forward chevron_left chevron_right undo redo fast_forward fast_rewind "
base_url=https://raw.githubusercontent.com/google/material-design-icons/master/symbols/android
out_dir=app/src/main/res/drawable
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
mkdir -p "$out_dir"

failed=0
for name in "$@"; do
  symbol=${name%_fill1}
  url="$base_url/$symbol/materialsymbolsrounded/${name}_24px.xml"
  code=$(curl -sS -o "$tmp" -w '%{http_code}' "$url") || code=000
  if [ "$code" != 200 ]; then
    echo "fetch-symbols: $name: HTTP $code ($url)" >&2
    failed=1
    continue
  fi
  mirror=0
  case "$mirrored" in *" $symbol "*) mirror=1 ;; esac
  # Drop the tint attribute and its leading whitespace, so the closing ">" stays on the line before.
  MIRROR=$mirror perl -0pe 's/\s*android:tint="[^"]*"//; s/(android:viewportHeight="[^"]*")/$1\n    android:autoMirrored="true"/ if $ENV{MIRROR} && !/autoMirrored/' \
    "$tmp" > "$out_dir/ic_$name.xml"
  grep -q '<vector' "$out_dir/ic_$name.xml" || { echo "fetch-symbols: $name: not a vector drawable" >&2; rm -f "$out_dir/ic_$name.xml"; failed=1; continue; }
  echo "ic_$name.xml"
done
exit "$failed"
