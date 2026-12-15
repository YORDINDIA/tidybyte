#!/usr/bin/env bash
# Builds and checks the standard release bundle, then prints a summary table. Run it from any directory.
#
#   scripts/release.sh               gate, build the APK and AAB, verify the signature, print the table
#   scripts/release.sh --self-test   check the key-name and version parsers on fixtures (the gate runs this)
#
# Steps:
#   1. keystore.properties exists, is git-ignored, and has the keys storePassword, keyPassword, keyAlias and
#      storeFile. Only the key names are read. No value is printed.
#   2. scripts/gate.sh
#   3. :app:assembleStandardRelease and :app:bundleStandardRelease
#   4. jarsigner -verify on the AAB, and the AAB signer certificate SHA-256 equals the SHA-256 of the keyAlias
#      entry in the keystore.
#   5. Run scripts/check-boundary.sh --apk <apk> and scripts/check-manifest.sh --apk <apk> --deps <file>.
#      Run scripts/check-r8-rules.sh without arguments. It reads the standardRelease mapping and DEX files.
#   6. Version code and version name from the APK manifest (versionCode and versionName come from
#      app/build.gradle.kts, which this script does not edit).
#
# The release check does not upload, and it does not call bundletool.
#
# Exit 0: all steps passed. Exit 1: a check failed. Exit 2: usage or tool error.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

die() { echo "release: $*" >&2; exit 2; }

# Prints the keys missing from a keystore properties file, one per line. Prints nothing when all four are present.
missing_keys() {
  local k
  for k in storePassword keyPassword keyAlias storeFile; do
    grep -q "^${k}=." "$1" || echo "$k"
  done
}

# Prints the versionCode and versionName from an aapt2 "dump badging" file.
version_of() {
  awk -F"'" '/^package:/ { for (i = 1; i <= NF; i++) { if ($i ~ /versionCode=$/) vc = $(i + 1); if ($i ~ /versionName=$/) vn = $(i + 1) } }
    END { print vc "\t" vn }' "$1"
}

if [ "${1:-}" = --self-test ]; then
  [ $# -eq 1 ] || die "--self-test takes no arguments"
  f=scripts/fixtures/release
  pass=0 fail=0
  ok() { if [ "$1" = "$2" ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "self-test FAILED: $3 (got '$1', want '$2')"; fi; }
  ok "$(missing_keys "$f/keystore-ok.properties" | tr '\n' ' ')" "" "four keys present"
  ok "$(missing_keys "$f/keystore-short.properties" | tr '\n' ' ')" "keyAlias storeFile " "two keys missing"
  ok "$(version_of "$f/badging.txt")" "$(printf '7\t2.3.1')" "version parse"
  [ "$fail" -eq 0 ] || { echo "release: self-test FAILED ($fail of $((pass + fail)))"; exit 1; }
  echo "release: self-test OK ($pass cases)"
  exit 0
fi

[ $# -eq 0 ] || die "usage: scripts/release.sh [--self-test]"

# 1. Keystore: presence, git-ignore and key names only.
kp=keystore.properties
[ -f "$kp" ] || die "$kp is missing. Create it with the four keys (storePassword, keyPassword, keyAlias, storeFile). See android/docs/RELEASE_AUDIT.md."
git check-ignore -q "$kp" || die "$kp is not git-ignored"
miss=$(missing_keys "$kp")
[ -z "$miss" ] || die "$kp lacks: $(printf '%s ' "$miss")"
storefile=$(awk -F= '/^storeFile=/ { sub(/^storeFile=/, ""); print; exit }' "$kp")
alias_name=$(awk -F= '/^keyAlias=/ { sub(/^keyAlias=/, ""); print; exit }' "$kp")
[ -f "$storefile" ] || die "the storeFile in $kp does not exist"
echo "keystore: $kp has the four keys; alias $alias_name"

# 2. Gate.
echo "==> gate"
scripts/gate.sh

# 3. Build.
echo "==> assembleStandardRelease bundleStandardRelease"
# shellcheck source=scripts/env.sh
source scripts/env.sh >/dev/null 2>&1 || true
./gradlew :app:assembleStandardRelease :app:bundleStandardRelease

apk=app/build/outputs/apk/standard/release/app-standard-release.apk
aab=app/build/outputs/bundle/standardRelease/app-standard-release.aab
[ -f "$apk" ] && [ -f "$aab" ] || die "release outputs not found"

# 4. Signature. The keystore password goes in an environment variable, never in the argument list.
echo "==> jarsigner -verify"
verify=$(jarsigner -verify "$aab" 2>&1 || true)
case "$verify" in *"jar verified"*) ;; *) echo "$verify"; die "the AAB is not verified by jarsigner" ;; esac

aab_sha=$(keytool -printcert -jarfile "$aab" 2>/dev/null | awk '/SHA256:/ { print $2; exit }')
store_pass=$(awk -F= '/^storePassword=/ { sub(/^storePassword=/, ""); print; exit }' "$kp")
key_sha=$(TB_STOREPASS="$store_pass" keytool -list -v -keystore "$storefile" -alias "$alias_name" -storepass:env TB_STOREPASS 2>/dev/null \
  | awk '/SHA256:/ { print $2; exit }')
unset store_pass
[ -n "$aab_sha" ] && [ "$aab_sha" = "$key_sha" ] || die "the AAB signer does not match alias $alias_name"

# 5. The release checks that CI runs (.github/workflows/android.yml).
echo "==> release checks"
scripts/check-boundary.sh --apk "$apk"
scripts/check-r8-rules.sh
deps_file=$(mktemp)
badging_file=$(mktemp)
trap 'rm -f "$deps_file" "$badging_file"' EXIT
./gradlew :app:dependencies --configuration standardReleaseRuntimeClasspath > "$deps_file"
scripts/check-manifest.sh --apk "$apk" --deps "$deps_file"

# 6. Version.
aapt2=$(printf '%s\n' "${ANDROID_HOME:-/nonexistent}"/build-tools/*/aapt2 | sort -V | tail -n 1)
[ -x "$aapt2" ] || die "aapt2 not found (run: source scripts/env.sh)"
badging=$("$aapt2" dump badging "$apk")
printf '%s\n' "$badging" > "$badging_file"
IFS=$'\t' read -r vcode vname < <(version_of "$badging_file")
[ -n "$vcode" ] && [ -n "$vname" ] || die "no version in the APK manifest"

mb() { awk -v b="$(wc -c < "$1")" 'BEGIN { printf "%.1f MB", b / 1048576 }'; }
zipalign=$(printf '%s\n' "${ANDROID_HOME:-/nonexistent}"/build-tools/*/zipalign | sort -V | tail -n 1)
align=$("$zipalign" -c -P 16 -v 4 "$apk" >/dev/null 2>&1 && echo pass || echo FAIL)
[ "$align" = pass ] || die "the APK fails the 16 KB alignment check"

echo
echo "RELEASE SUMMARY"
printf '  %-14s %s\n' "versionCode" "$vcode"
printf '  %-14s %s\n' "versionName" "$vname"
printf '  %-14s %s (%s)\n' "APK" "$(mb "$apk")" "$apk"
printf '  %-14s %s (%s)\n' "AAB" "$(mb "$aab")" "$aab"
printf '  %-14s %s\n' "16 KB align" "$align"
printf '  %-14s %s\n' "INTERNET" "none"
printf '  %-14s %s (SHA-256 %s)\n' "signer" "$alias_name" "$aab_sha"
printf '  %-14s %s\n' "gate" "PASSED"
echo "release: OK"
