#!/usr/bin/env bash
# The plain release APK starts on a device (R8, Part 1). Run it from any directory.
#
#   scripts/check-release-start.sh <serial> [apk]     install, start, wait 10 s, read logcat
#   scripts/check-release-start.sh --self-test        check the fixtures in scripts/fixtures/release-start
#
# The script does not start an emulator. Pass the serial of a device or emulator that is already running.
# The default APK is app/build/outputs/apk/standard/release/app-standard-release.apk (run assembleStandardRelease first).
#
# Fails when, after the app starts, logcat shows, for this app:
#   "Could not instantiate", "ClassNotFoundException", "NoSuchMethodException", or "FATAL EXCEPTION"
# A line counts for the app when it names com.sakshammittal.tidybyte or comes from the app's process
# (the PID captured after launch). A "FATAL EXCEPTION" block counts when it names the app's process.
#
# shortcut: the PID is read 10 s after launch. A process that dies and restarts with a new PID before that
# is seen only by its package name. Upgrade to `adb logcat --pid` tracking if this misses a crash.
#
# Exit 0: no crash. Exit 1: a crash or a failed start (each line is printed). Exit 2: usage or tool error.
set -euo pipefail
self="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
cd "$(dirname "${BASH_SOURCE[0]}")/.."

pkg=com.sakshammittal.tidybyte
activity=$pkg/.app.MainActivity
default_apk=app/build/outputs/apk/standard/release/app-standard-release.apk

die() { echo "check-release-start: $*" >&2; exit 2; }

# Prints each log line that is an error for the app. $1 is the logcat text file, $2 the app PID or empty.
scan() {
  awk -v pkg="$pkg" -v pid="$2" '
    /Could not instantiate|ClassNotFoundException|NoSuchMethodException|FATAL EXCEPTION/ {
      if (index($0, pkg) > 0 || (pid != "" && $3 == pid)) print
    }
    /Process: com\.sakshammittal\.tidybyte,/ { print }' "$1"
}

if [ "${1:-}" = "--self-test" ]; then
  [ $# -eq 1 ] || die "--self-test takes no arguments"
  fixtures=scripts/fixtures/release-start
  pass=0 fail=0
  expect() { # $1 name, $2 expected exit, $3 logcat file, $4 pid
    local got=0
    "$self" --logcat-file "$3" --pid "$4" >/dev/null 2>&1 || got=$?
    if [ "$got" -eq "$2" ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "self-test FAILED: $1 (exit $got, want $2)"; fi
  }
  expect "a clean start passes" 0 "$fixtures/clean.log" 4242
  expect "a crash of the app fails" 1 "$fixtures/crash.log" 4242
  expect "a class error from the app's PID fails" 1 "$fixtures/pid.log" 4242
  expect "another app's class error passes" 0 "$fixtures/other.log" 4242
  [ "$fail" -eq 0 ] || { echo "check-release-start: self-test FAILED ($fail of $((pass + fail)))"; exit 1; }
  echo "check-release-start: self-test OK ($pass cases)"
  exit 0
fi

# Internal mode for the self-test: scan a saved logcat file, no device.
if [ "${1:-}" = "--logcat-file" ]; then
  [ $# -eq 4 ] || die "usage: --logcat-file <file> --pid <pid>"
  [ -n "$2" ] && [[ $2 != --* ]] && [ -f "$2" ] || die "--logcat-file needs an existing file"
  [[ $4 =~ ^[0-9]+$ ]] || die "--pid needs a numeric process ID"
  hits=$(scan "$2" "$4")
  if [ -n "$hits" ]; then printf '%s\n' "$hits" | sed 's/^/RELEASE START: /'; echo "check-release-start: FAILED"; exit 1; fi
  echo "check-release-start: OK"
  exit 0
fi

[ $# -ge 1 ] && [ $# -le 2 ] || die "usage: scripts/check-release-start.sh <serial> [apk]"
serial=$1
[ -n "$serial" ] && [[ $serial != --* ]] || die "a device serial is required"
apk=${2-$default_apk}
[ -n "$apk" ] && [[ $apk != --* ]] || die "an APK path is required"
[ -f "$apk" ] || die "no APK at $apk (run: ./gradlew assembleStandardRelease)"
case "$apk" in *release*.apk) ;; *) die "$apk is not a release APK" ;; esac

# shellcheck source=/dev/null
source scripts/env.sh >/dev/null 2>&1 || true
command -v adb >/dev/null || die "adb not found (run: source scripts/env.sh)"
state=$(adb -s "$serial" get-state 2>/dev/null || true)
[ "$state" = device ] || die "device $serial is not running (state: ${state:-none}). Start it first; this script does not start an emulator."

echo "==> install $apk on $serial"
adb -s "$serial" install -r "$apk" >/dev/null || die "install failed"

adb -s "$serial" logcat -c
echo "==> start $activity"
start_out=$(adb -s "$serial" shell am start -n "$activity" 2>&1 || true)
case "$start_out" in
  *Error*) echo "RELEASE START: the activity did not start:"; printf '%s\n' "$start_out" | sed 's/^/  /'; echo "check-release-start: FAILED"; exit 1 ;;
esac

echo "==> wait 10 s"
sleep 10
pid=$(adb -s "$serial" shell pidof "$pkg" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)
log=$(mktemp)
trap 'rm -f "$log"' EXIT
adb -s "$serial" logcat -d -v threadtime > "$log"
hits=$(scan "$log" "$pid")
if [ -n "$hits" ]; then
  printf '%s\n' "$hits" | sed 's/^/RELEASE START: /'
  echo "check-release-start: FAILED"
  exit 1
fi
echo "check-release-start: OK (app PID ${pid:-not running})"
