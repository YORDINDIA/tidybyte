#!/usr/bin/env bash
# The no-network and dependency boundary (SAFE-12). Run it from any directory.
#
#   scripts/check-boundary.sh               source and dependency rules
#   scripts/check-boundary.sh --apk <apk>   the same, and the APK must not request INTERNET
#
# Rules:
#   1. Network APIs only in app/src/google*: java.net.URL, URL(, HttpURLConnection, OkHttp, io.ktor,
#      any Socket( (also ServerSocket( and LocalSocket(), any WebView, .openConnection(. Test source
#      sets and generated values*/ resources are not scanned.
#   2. A feature.<name> package imports no other feature.<name> package. A core package imports
#      no feature package. The unit is the first segment after "feature.", so
#      feature.cleanup.duplicates may import feature.cleanup.common.
#   3. gradle/libs.versions.toml lists only approved libraries and plugins. play-services-auth and
#      androidx.browser are google-only, junit and Robolectric are test-only, and build files declare
#      no dependency outside the catalog.
#   4. With --apk: `aapt2 dump permissions` shows no INTERNET line.
#
# Exit 0: clean. Exit 1: a rule is broken (each break is printed). Exit 2: usage or tool error.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

root=com.sakshammittal.tidybyte
catalog=gradle/libs.versions.toml
failed=0

die() { echo "check-boundary: $*" >&2; exit 2; }
broken() { echo "BOUNDARY: $*"; failed=1; }
report() { # Prints each line of $1 as a broken rule.
  local line
  while IFS= read -r line; do [ -z "$line" ] || broken "$line"; done <<< "$1"
}

apk=""
if [ $# -gt 0 ]; then
  { [ "$1" = --apk ] && [ $# -eq 2 ]; } || die "usage: scripts/check-boundary.sh [--apk <path>]"
  [ -n "$2" ] && [[ $2 != --* ]] || die "--apk needs a file path"
  apk=$2
fi

# 1. Network APIs outside the google source sets.
check_network() {
  local dir hits rc=0
  local net='java\.net\.(URL|URLConnection|HttpURLConnection|Socket|ServerSocket|DatagramSocket)([^A-Za-z0-9_]|$)|(^|[^A-Za-z0-9_])URL\(|Https?URLConnection|Socket\(|[Oo][Kk][Hh][Tt][Tt][Pp]|io\.ktor|WebView|\.openConnection\('
  set --
  for dir in app/src/*/; do
    case "$dir" in app/src/google*|app/src/test*|app/src/androidTest*) ;; *) set -- "$@" "$dir" ;; esac
  done
  [ $# -gt 0 ] || die "no source sets under app/src"
  hits=$(grep -rnE --include='*.kt' --include='*.java' --include='*.xml' --exclude-dir='values*' "$net" "$@") || rc=$?
  case $rc in
    0) report "$(printf '%s\n' "$hits" | sed 's/^/network API outside app\/src\/google: /')" ;;
    1) ;;
    *) die "grep failed with exit $rc" ;;
  esac
}

# 2. Feature and core imports.
check_imports() {
  local out
  out=$(find app/src -type f -name '*.kt' | sort | awk -v root="$root" '
    function unit(p,   rest, i) { # "feature.<name>" for a feature package, else ""
      if (index(p, root ".feature.") != 1) return ""
      rest = substr(p, length(root ".feature.") + 1)
      i = index(rest, ".")
      if (i) rest = substr(rest, 1, i - 1)
      return "feature." rest
    }
    {
      file = $0; n = 0; pkg = ""; own = ""; core = 0
      while ((r = (getline line < file)) > 0) {
        n++
        if (line ~ /^[[:space:]]*package[[:space:]]/) {
          pkg = line
          sub(/^[[:space:]]*package[[:space:]]+/, "", pkg); sub(/[[:space:];].*$/, "", pkg)
          own = unit(pkg)
          core = (pkg == root ".core" || index(pkg, root ".core.") == 1)
          continue
        }
        if (line !~ /^[[:space:]]*import[[:space:]]/) continue
        imp = line
        sub(/^[[:space:]]*import[[:space:]]+/, "", imp); sub(/[[:space:];].*$/, "", imp)
        if (index(imp, root ".feature.") != 1) continue
        if (core) print file ":" n ": core package " pkg " imports " imp
        else if (own != "" && unit(imp) != own) print file ":" n ": " own " imports " imp " (features talk through core and app.navigation)"
      }
      if (r < 0) { print "cannot read " file > "/dev/stderr"; exit 2 }
      close(file)
    }') || die "import scan failed"
  report "$out"
}

# 3. Approved libraries and plugins, and dependency scopes in the build files.
check_dependencies() {
  local out
  [ -f "$catalog" ] || die "$catalog not found"
  # The $0 in the program below is awk's.
  # shellcheck disable=SC2016
  out=$(find . -maxdepth 2 -name '*.gradle.kts' | sort | xargs awk -v cat="$catalog" '
    function trim(s) { sub(/^[[:space:]]+/, "", s); sub(/[[:space:]]+$/, "", s); return s }
    function val(s, key,   v) { # The value of key = "..." in an inline table, else "".
      if (!match(s, "(^|[{,[:space:]])" key "[[:space:]]*=[[:space:]]*\"[^\"]*\"")) return ""
      v = substr(s, RSTART, RLENGTH); sub(/^[^"]*"/, "", v); sub(/"$/, "", v)
      return v
    }
    function approved(c,   g) {
      g = c; sub(/:.*/, "", g)
      return g ~ /^androidx\./ || g == "com.google.mlkit" || c == "com.google.android.play:review" ||
        c == "com.google.android.gms:play-services-auth" || g == "com.google.ai.edge.litert" ||
        g == "org.jetbrains.kotlinx" || g == "org.jetbrains.kotlin" || g == "com.google.devtools.ksp" ||
        g == "com.android.tools.build" || g == "junit" || g == "org.robolectric"
    }
    FILENAME == cat {
      line = $0; sub(/#.*/, "", line); line = trim(line)
      if (line == "") next
      if (line ~ /^\[/) { section = line; next }
      if (section != "[libraries]" && section != "[plugins]") next
      where = FILENAME ":" FNR ": "
      alias = line; sub(/[[:space:]]*=.*/, "", alias)
      rhs = line; sub(/^[^=]*=[[:space:]]*/, "", rhs)
      if (section == "[plugins]") {
        id = (rhs ~ /^"/) ? rhs : val(rhs, "id")
        gsub(/"/, "", id); sub(/:.*/, "", id)
        if (id == "") print where "cannot parse this plugin line, so the check fails: " line
        else if (!(id ~ /^com\.android\./ || id ~ /^org\.jetbrains\.kotlin(\.|$)/ || id == "com.google.devtools.ksp" || id ~ /^androidx\./))
          print where "plugin " id " is not approved (see Network and dependencies in AGENTS.md)"
        next
      }
      c = ""
      if (rhs ~ /^"/) { s = rhs; gsub(/"/, "", s); if (split(s, p, ":") >= 2) c = p[1] ":" p[2] }
      else if (val(rhs, "module") != "") c = val(rhs, "module")
      else if (val(rhs, "group") != "" && val(rhs, "name") != "") c = val(rhs, "group") ":" val(rhs, "name")
      if (c == "") { print where "cannot parse this library line, so the check fails: " line; next }
      if (!approved(c)) print where "library " c " is not approved (see Network and dependencies in AGENTS.md)"
      acc = "libs." alias; gsub(/[-_]/, ".", acc); gsub(/\./, "[.]", acc)
      acc = acc "([^A-Za-z0-9_.]|$)"
      if (c == "com.google.android.gms:play-services-auth" || c == "androidx.browser:browser") { scope[acc] = "google"; coord[acc] = c }
      else if (c ~ /^(junit|org\.robolectric):/) { scope[acc] = "test"; coord[acc] = c }
      next
    }
    /^[[:space:]]*\/\// { next }
    {
      where = FILENAME ":" FNR ": "
      for (re in scope) {
        if ($0 !~ re) continue
        if (scope[re] == "google" && $0 !~ /google[A-Za-z]*Implementation/)
          print where coord[re] " is for the google flavor only (googleImplementation): " trim($0)
        if (scope[re] == "test" && $0 !~ /(^|[^A-Za-z])(test|androidTest)[A-Za-z]*Implementation/)
          print where coord[re] " is test-only (testImplementation or androidTestImplementation): " trim($0)
      }
      if ($0 ~ /(^|[^A-Za-z0-9_])[A-Za-z]*([Ii]mplementation|[Aa]pi|[Cc]ompileOnly|[Rr]untimeOnly|[Kk]sp|[Kk]apt|[Aa]nnotationProcessor|lintChecks)"?[[:space:]]*\([[:space:]]*((enforcedPlatform|platform)\([[:space:]]*)?("[^"]*:|files\(|fileTree\()/ ||
          $0 ~ /(id|kotlin)\([[:space:]]*"[^"]+"[[:space:]]*\)[[:space:]]+version/)
        print where "declare dependencies and plugins in " cat ": " trim($0)
    }' "$catalog") || die "dependency scan failed"
  report "$out"
}

# 4. The APK requests no INTERNET permission.
check_apk() {
  local aapt2 sdk perms count
  [ -f "$apk" ] || die "no APK at $apk"
  aapt2=$(command -v aapt2 || true)
  if [ -z "$aapt2" ]; then
    sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
    [ -n "$sdk" ] || die "aapt2 is not on PATH and ANDROID_HOME is not set (run: source scripts/env.sh)"
    aapt2=$(printf '%s\n' "$sdk"/build-tools/*/aapt2 | sort -V | tail -n 1)
  fi
  [ -x "$aapt2" ] || die "aapt2 not found ($aapt2)"
  perms=$("$aapt2" dump permissions "$apk") || die "aapt2 dump permissions failed for $apk"
  count=$(printf '%s\n' "$perms" | grep -c "'android\.permission\.INTERNET'" || true)
  if [ "$count" -ne 0 ]; then
    broken "$apk requests android.permission.INTERNET ($count lines in aapt2 dump permissions)"
  else
    echo "APK: 0 INTERNET lines in $apk"
  fi
}

check_network
check_imports
check_dependencies
[ -z "$apk" ] || check_apk

if [ "$failed" -ne 0 ]; then
  echo "check-boundary: FAILED"
  exit 1
fi
echo "check-boundary: OK"
