#!/usr/bin/env bash
# The gate. Every build agent runs it before each commit, and CI runs it. Run it from any directory.
#
#   scripts/gate.sh          all steps
#   scripts/gate.sh --fast   all steps except lintStandardDebug
#
# Steps, in order. The gate stops at the first failure and prints "GATE FAILED: <step>".
#   1. strings     build the shared catalog, verify generated Android resources, and test the pipeline
#   2. boundary    scripts/check-boundary.sh
#   3. delete      scripts/check-no-permanent-delete.sh
#   4. selfchecks  the --self-test modes of the release scripts (R8, manifest, release, device start)
#   5. gradle      assembleStandardDebug lintStandardDebug testStandardDebugUnitTest
#   6. google      compileGoogleDebugKotlin, googlephotos tests under the google flavor (dummy client ID)
#   7. schema      the exported Room schema in app/schemas has no unstaged change or untracked file
# Standard variants only: tasks for every variant also build google, which fails without
# GOOGLE_OAUTH_CLIENT_ID by design.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# env.sh also has zsh branches, which shellcheck cannot parse.
# shellcheck source=/dev/null
source scripts/env.sh

lint=lintStandardDebug
case "${1:-}" in
  "") ;;
  --fast) lint="" ;;
  *) echo "usage: scripts/gate.sh [--fast]" >&2; exit 2 ;;
esac

strings_check() {
  node ../ios/scripts/localization/build-catalog.mjs &&
    node scripts/localization/build.mjs --check &&
    node --test scripts/localization/*.test.mjs
}
selfchecks() {
  scripts/check-r8-rules.sh --self-test && scripts/check-manifest.sh --self-test &&
    scripts/check-release-start.sh --self-test && scripts/release.sh --self-test
}
gradle_build() { ./gradlew assembleStandardDebug ${lint:+"$lint"} testStandardDebugUnitTest; }
# The google flavor needs a client ID. The dummy value is a command-line argument only, never a file.
google_build() {
  ./gradlew compileGoogleDebugKotlin testGoogleDebugUnitTest --tests '*googlephotos*' \
    -PGOOGLE_OAUTH_CLIENT_ID=gate.apps.googleusercontent.com
}
schema_check() {
  local untracked
  git diff --exit-code -- app/schemas || { echo "The Room schema changed. Commit app/schemas."; return 1; }
  untracked=$(git ls-files --others --exclude-standard -- app/schemas) || return 1
  [ -z "$untracked" ] || { printf 'Untracked schema files. Commit them:\n%s\n' "$untracked"; return 1; }
}

times=""
step() {
  local name=$1 start=$SECONDS
  shift
  echo "==> $name"
  if ! "$@"; then
    echo "GATE FAILED: $name ($((SECONDS - start))s)"
    exit 1
  fi
  times+="$(printf '  %-9s %5ss' "$name" $((SECONDS - start)))"$'\n'
}

step strings strings_check
step boundary scripts/check-boundary.sh
step delete scripts/check-no-permanent-delete.sh
step selfchecks selfchecks
step gradle gradle_build
step google google_build
step schema schema_check

printf '\nStep times:\n%s  %-9s %5ss\n' "$times" total "$SECONDS"
if [ -n "$lint" ]; then echo "GATE PASSED"; else echo "GATE PASSED (--fast: lint skipped)"; fi
