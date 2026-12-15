#!/usr/bin/env bash
# The merged release manifest meets the release audit (SAFE-12, PRD section 12). Run it from any directory.
#
#   scripts/check-manifest.sh --apk <apk> [--deps <file>]     check a built release APK
#   scripts/check-manifest.sh --manifest <xml> [--deps <file>] check a merged manifest file
#   scripts/check-manifest.sh --self-test                     check the fixtures in scripts/fixtures/manifest
#
# --deps is the output of: ./gradlew :app:dependencies --configuration standardReleaseRuntimeClasspath
#
# Rules:
#   1. No android.permission.INTERNET in the merged manifest.
#   2. The application has allowBackup="false".
#   3. Exported components of this app are MainActivity only. An exported component from a library must
#      name a permission, so that only the system or a signed caller can use it.
#   4. No ML Kit datatransport backend is registered (meta-data "backend:com.google.android.datatransport...").
#   5. Every uses-permission has a row in android/docs/RELEASE_AUDIT.md.
#   6. With --deps: no billing library on the standardRelease runtime classpath.
#
# shortcut: the APK is read through apkanalyzer, which the SDK cmdline-tools provide. The XML is parsed with
# the Python standard library. Upgrade to a checked-in manifest diff if the parser misses a rule.
#
# Exit 0: every rule holds. Exit 1: a rule is broken (each is printed). Exit 2: usage or tool error.
set -euo pipefail
self="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
cd "$(dirname "${BASH_SOURCE[0]}")/.."

audit=docs/RELEASE_AUDIT.md
die() { echo "check-manifest: $*" >&2; exit 2; }

if [ "${1:-}" = --self-test ]; then
  [ $# -eq 1 ] || die "--self-test takes no arguments"
  f=scripts/fixtures/manifest
  pass=0 fail=0
  expect() { # $1 name, $2 expected exit, then the arguments
    local name=$1 want=$2 got=0
    shift 2
    "$self" "$@" >/dev/null 2>&1 || got=$?
    if [ "$got" -eq "$want" ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "self-test FAILED: $name (exit $got, want $want)"; fi
  }
  expect "a compliant manifest passes" 0 --manifest "$f/good.xml" --deps "$f/deps-good.txt" --audit "$f/audit.md"
  expect "INTERNET, backup, exports and an unaudited permission fail" 1 --manifest "$f/bad.xml" --audit "$f/audit.md"
  expect "a billing library on the classpath fails" 1 --manifest "$f/good.xml" --deps "$f/deps-billing.txt" --audit "$f/audit.md"
  for option in --apk --manifest --deps --audit; do
    expect "$option requires a path" 2 "$option"
    expect "$option rejects an empty path" 2 "$option" ""
    expect "$option rejects the next flag as a path" 2 "$option" --self-test
  done
  [ "$fail" -eq 0 ] || { echo "check-manifest: self-test FAILED ($fail of $((pass + fail)))"; exit 1; }
  echo "check-manifest: self-test OK ($pass cases)"
  exit 0
fi

apk="" manifest="" deps=""
while [ $# -gt 0 ]; do
  case "$1" in
    --apk|--manifest|--deps|--audit)
      [ $# -ge 2 ] && [ -n "$2" ] && [[ $2 != --* ]] || die "$1 needs a file path"
      case "$1" in
        --apk) apk=$2 ;;
        --manifest) manifest=$2 ;;
        --deps) deps=$2 ;;
        --audit) audit=$2 ;;
      esac
      shift 2
      ;;
    *) die "usage: scripts/check-manifest.sh --apk <apk> | --manifest <xml> [--deps <file>]" ;;
  esac
done
[ -n "$apk" ] || [ -n "$manifest" ] || die "pass --apk <apk> or --manifest <xml>"
[ -f "$audit" ] || die "$audit not found"
[ -z "$deps" ] || [ -f "$deps" ] || die "$deps not found"

tmp=""
trap '[ -z "$tmp" ] || rm -f "$tmp"' EXIT
if [ -n "$apk" ]; then
  [ -f "$apk" ] || die "no APK at $apk"
  # shellcheck source=scripts/env.sh
  source scripts/env.sh >/dev/null 2>&1 || true
  apkanalyzer="${ANDROID_HOME:-/nonexistent}/cmdline-tools/latest/bin/apkanalyzer"
  [ -x "$apkanalyzer" ] || die "apkanalyzer not found under ANDROID_HOME/cmdline-tools/latest/bin"
  tmp=$(mktemp)
  "$apkanalyzer" manifest print "$apk" > "$tmp" || die "apkanalyzer failed on $apk"
  manifest=$tmp
fi
[ -f "$manifest" ] || die "no manifest at $manifest"

python3 - "$manifest" "$audit" "${deps:-}" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

manifest_path, audit_path, deps_path = sys.argv[1], sys.argv[2], sys.argv[3]
A = "{http://schemas.android.com/apk/res/android}"
APP = "com.sakshammittal.tidybyte"
broken = []

def bad(msg):
    broken.append(msg)

root = ET.parse(manifest_path).getroot()
app = root.find("application")
if app is None:
    bad("the manifest has no application element")
    app = ET.Element("application")

# 1. INTERNET.
perms = [p.get(A + "name") for p in root.findall("uses-permission")]
if "android.permission.INTERNET" in perms:
    bad("android.permission.INTERNET is requested (SAFE-12)")

# 2. Backup.
if app.get(A + "allowBackup") != "false":
    bad('application does not set android:allowBackup="false"')

# 3. Exported components.
owned_exports = []
for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
    for el in app.iter(tag):
        if el.get(A + "exported") != "true":
            continue
        name = el.get(A + "name") or ""
        if name.startswith(APP):
            owned_exports.append(name)
        elif not el.get(A + "permission"):
            bad(f"library component {name} is exported without a permission")
expected = [APP + ".app.MainActivity"]
if sorted(owned_exports) != sorted(expected):
    bad(f"this app exports {sorted(owned_exports)}, expected {expected}")

# 4. ML Kit datatransport backend.
for md in app.iter("meta-data"):
    key = md.get(A + "name") or ""
    if key.startswith("backend:com.google.android.datatransport"):
        bad(f"datatransport backend still registered: {key}")

# 5. Every permission has an audit row. The row must name it in backticks, so a longer name does not match.
audit_text = open(audit_path, encoding="utf-8").read()
for p in sorted(set(perms)):
    if p and f"`{p}`" not in audit_text:
        bad(f"permission {p} has no row in {audit_path}")

# 6. Billing on the runtime classpath.
if deps_path:
    for line in open(deps_path, encoding="utf-8"):
        if re.search(r"billing", line, re.IGNORECASE):
            bad(f"billing library on the standardRelease runtime classpath: {line.strip()}")

if broken:
    for b in broken:
        print("MANIFEST: " + b)
    print("check-manifest: FAILED")
    sys.exit(1)
print(f"check-manifest: OK ({len(set(perms))} permissions, {len(owned_exports)} app exports)")
PY
