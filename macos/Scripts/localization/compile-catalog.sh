#!/bin/sh
# Compile into a fresh directory so that removing the last plural for a
# locale cannot leave an old stringsdict in SwiftPM's incremental outputs.
set -eu
target=$1
output=$2
scripts=$(dirname "$0")
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
/usr/bin/python3 "$scripts/render-catalog.py" "$target" "$stage/Localizable.xcstrings"
xcrun xcstringstool compile "$stage/Localizable.xcstrings" --output-directory "$stage" --serialization-format binary

# xcstringstool omits unused table types. SwiftPM needs its declared
# outputs on both clean and incremental builds, so supply empty dictionaries.
# Only install after the complete catalog compiled successfully.
/usr/bin/python3 - "$scripts/plural-categories.json" "$stage" "$output" <<'PY'
import json
import plistlib
import sys
from pathlib import Path

categories, stage, output = map(Path, sys.argv[1:])
empty = plistlib.dumps({}, fmt=plistlib.FMT_BINARY)
for language in json.loads(categories.read_text()):
    folder = language + ".lproj"
    destination = output / folder
    destination.mkdir(parents=True, exist_ok=True)
    for name in ("Localizable.strings", "Localizable.stringsdict"):
        source = stage / folder / name
        (destination / name).write_bytes(source.read_bytes() if source.is_file() else empty)
PY
