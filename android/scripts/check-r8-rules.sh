#!/usr/bin/env bash
# The R8 keep rules in app/proguard-rules.pro match the release build (SP7b). Run it from any directory.
#
#   scripts/check-r8-rules.sh                 check the last standardRelease build (run it after assembleStandardRelease)
#   scripts/check-r8-rules.sh --self-test     check the fixtures in scripts/fixtures/r8 (the gate runs this)
#
# R8 does not warn when a -assumenosideeffects name matches no class, so a stale name, after an ML Kit
# update for example, silently stops the rule. Rules checked:
#   1. Each `-assumenosideeffects class X` names a class that the release build saw: X appears in
#      mapping.txt as a class or as the origin of an inlined member, or as a class in the dex.
#   2. Each `-keep class * implements I { <init>(); }` keeps a no-arg constructor in every class that
#      implements I in the release dex. At least one implementer must exist.
#
# shortcut: method signatures are not checked. R8 removes dead methods without a mapping entry, so a
# renamed method cannot be told apart from a removed one. Upgrade if a rule starts to name a live method.
#
# Exit 0: every rule matches. Exit 1: a rule matches nothing (each is printed). Exit 2: usage or tool error.
set -euo pipefail
self="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
cd "$(dirname "${BASH_SOURCE[0]}")/.."

rules=app/proguard-rules.pro
mapping=app/build/outputs/mapping/standardRelease/mapping.txt
dexdump_text=""
dexes=()
self_test=0

die() { echo "check-r8-rules: $*" >&2; exit 2; }

if [ "${1:-}" = --self-test ]; then
  [ $# -eq 1 ] || die "--self-test takes no arguments"
  self_test=1
  shift
fi
while [ $# -gt 0 ]; do
  case "$1" in
    --rules|--mapping|--dexdump)
      [ $# -ge 2 ] && [ -n "$2" ] && [[ $2 != --* ]] || die "$1 needs a file path"
      case "$1" in
        --rules) rules=$2 ;;
        --mapping) mapping=$2 ;;
        --dexdump) dexdump_text=$2 ;;
      esac
      shift 2
      ;;
    *) die "usage: scripts/check-r8-rules.sh [--self-test] | [--rules f] [--mapping f] [--dexdump f]" ;;
  esac
done

if [ "$self_test" -eq 1 ]; then
  fixtures=scripts/fixtures/r8
  pass=0 fail=0
  expect() { # $1 name, $2 expected exit, then the arguments
    local name=$1 want=$2 got=0
    shift 2
    "$self" "$@" >/dev/null 2>&1 || got=$?
    if [ "$got" -eq "$want" ]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "self-test FAILED: $name (exit $got, want $want)"; fi
  }
  expect "every rule matches" 0 --rules "$fixtures/good/rules.pro" --mapping "$fixtures/good/mapping.txt" --dexdump "$fixtures/good/dexdump.txt"
  expect "a stale class name fails" 1 --rules "$fixtures/stale/rules.pro" --mapping "$fixtures/good/mapping.txt" --dexdump "$fixtures/good/dexdump.txt"
  expect "a registrar without a constructor fails" 1 --rules "$fixtures/good/rules.pro" --mapping "$fixtures/good/mapping.txt" --dexdump "$fixtures/noinit/dexdump.txt"
  expect "self-test must run alone" 2 --rules "$rules" --self-test
  for option in --rules --mapping --dexdump; do
    expect "$option requires a path" 2 "$option"
    expect "$option rejects an empty path" 2 "$option" ""
    expect "$option rejects the next flag as a path" 2 "$option" --self-test
  done
  [ "$fail" -eq 0 ] || { echo "check-r8-rules: self-test FAILED ($fail of $((pass + fail)))"; exit 1; }
  echo "check-r8-rules: self-test OK ($pass cases)"
  exit 0
fi

[ -f "$rules" ] || die "$rules not found"
[ -f "$mapping" ] || die "$mapping not found. Run: ./gradlew :app:assembleStandardRelease"

tmp=""
trap '[ -z "$tmp" ] || rm -f "$tmp"' EXIT
if [ -z "$dexdump_text" ]; then
  dexdump=$(printf '%s\n' "${ANDROID_HOME:-/nonexistent}"/build-tools/*/dexdump | sort -V | tail -n 1)
  [ -x "$dexdump" ] || die "dexdump not found under ANDROID_HOME (run: source scripts/env.sh)"
  for d in app/build/intermediates/dex/standardRelease/minifyStandardReleaseWithR8/classes*.dex; do
    [ -f "$d" ] || die "no release dex under app/build/intermediates/dex/standardRelease (run the release build)"
    dexes+=("$d")
  done
  tmp=$(mktemp)
  dexdump_text=$tmp
  for d in "${dexes[@]}"; do "$dexdump" "$d"; done > "$tmp" || die "dexdump failed"
fi
[ -f "$dexdump_text" ] || die "$dexdump_text not found"

broken=0
fail() { echo "R8 RULE: $*"; broken=1; }

# Whether $1 (a dotted class name) appears as a whole name in the mapping file.
in_mapping() {
  awk -v n="$1" '
    BEGIN { L = length(n) }
    {
      s = $0; p = index(s, n)
      while (p > 0) {
        pre = (p > 1) ? substr(s, p - 1, 1) : " "
        post = substr(s, p + L, 1)
        if (pre !~ /[A-Za-z0-9_$.]/ && post !~ /[A-Za-z0-9_$]/) { found = 1; exit }
        s = substr(s, p + 1); p = index(s, n)
      }
    }
    END { exit found ? 0 : 1 }' "$mapping"
}

# Whether the dexdump text declares the class $1 (a dotted name).
in_dex() {
  local slashed=${1//./\/}
  grep -F -q "'L${slashed};'" "$dexdump_text"
}

# Each class in the dex that implements $1 (a dotted name), and whether it has a no-arg constructor.
# Prints "bad <class>" for an implementer without one, and "count <n>".
implementers() {
  awk -v want="L${1//./\/};" '
    function flush() { if (cls != "" && impl) { if (!init) print "bad " cls; n++ } }
    /^Class #/ { flush(); cls = ""; impl = 0; init = 0; sect = ""; lastname = ""; next }
    /Class descriptor/ { if (match($0, /'"'"'L[^'"'"']*;'"'"'/)) cls = substr($0, RSTART + 1, RLENGTH - 2); next }
    /^  [^ ]/ { sect = ($0 ~ /^  Interfaces/) ? "iface" : ""; next }
    sect == "iface" && /^    #/ {
      if (match($0, /'"'"'L[^'"'"']*;'"'"'/)) { if (substr($0, RSTART + 1, RLENGTH - 2) == want) impl = 1 }
      next
    }
    /^      name +: / { lastname = $0; sub(/.*: '"'"'/, "", lastname); sub(/'"'"'$/, "", lastname); next }
    /^      type +: / { t = $0; sub(/.*: '"'"'/, "", t); sub(/'"'"'$/, "", t); if (lastname == "<init>" && t == "()V") init = 1; next }
    END { flush(); print "count " n + 0 }' "$dexdump_text"
}

checked=0
while IFS=$'\t' read -r kind name; do
  [ -n "$name" ] || continue
  checked=$((checked + 1))
  case "$kind" in
    class)
      if ! in_mapping "$name" && ! in_dex "$name"; then
        fail "$name is in neither $mapping nor the release dex. The -assumenosideeffects rule matches nothing (stale name?)."
      fi
      ;;
    implements)
      out=$(implementers "$name")
      count=$(printf '%s\n' "$out" | awk '$1 == "count" { print $2 }')
      if [ "$count" -eq 0 ]; then
        fail "no class in the release dex implements $name, so its -keep rule keeps nothing"
      fi
      while read -r bad cls; do
        if [ "$bad" = bad ]; then fail "$cls implements $name but has no no-arg constructor in the release dex"; fi
      done <<< "$out"
      ;;
  esac
done < <(awk '
  /^-assumenosideeffects class / { print "class\t" $3 }
  /^-keep class \* implements / { print "implements\t" $5 }' "$rules")

[ "$checked" -gt 0 ] || die "no -assumenosideeffects or -keep implements rules in $rules"

if [ "$broken" -ne 0 ]; then
  echo "check-r8-rules: FAILED"
  exit 1
fi
echo "check-r8-rules: OK ($checked rules)"
