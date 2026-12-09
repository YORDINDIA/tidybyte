#!/bin/bash
# Signs, notarizes, and packages Tidybyte. Uploading and publishing are
# separate, explicit steps.
#
# Direct channel (Developer ID):
#   SIGNING_IDENTITY="Developer ID Application: NAME (TEAMID)" \
#   NOTARY_PROFILE=tidybyte-notary \
#   SPARKLE_PUBLIC_KEY=... SPARKLE_PRIVATE_KEY_FILE=/secure/ed25519.key \
#   Scripts/package-release.sh direct
#
# Dry run without credentials: NO_SPARKLE=1 SIGNING_IDENTITY=- SKIP_NOTARIZE=1 \
#   Scripts/package-release.sh direct
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT_DIR"

usage() { echo "Usage: $0 [direct|app-store] [--preflight-only]" >&2; exit 2; }
die() { echo "Error: $*" >&2; exit 1; }

CHANNEL=direct
case "${1:-}" in
    direct|app-store) CHANNEL="$1"; shift ;;
esac
PREFLIGHT_ONLY=0
if [ "${1:-}" = "--preflight-only" ]; then PREFLIGHT_ONLY=1; shift; fi
[ "$#" -eq 0 ] || usage
: "${SIGNING_IDENTITY:?Set SIGNING_IDENTITY to the channel-specific application signing identity (- for the local Direct smoke only)}"

LOCAL_SMOKE=0
if [ "$CHANNEL" = direct ]; then
    # Exactly the documented local opt-out is allowed. Never let one inherited
    # environment flag turn a release into a non-notarized or non-updatable DMG.
    if [ "$SIGNING_IDENTITY" = "-" ] && [ "${NO_SPARKLE:-}" = 1 ] && [ "${SKIP_NOTARIZE:-}" = 1 ]; then
        LOCAL_SMOKE=1
    elif [ "$SIGNING_IDENTITY" = "-" ] || [ -n "${NO_SPARKLE:-}" ] || [ -n "${SKIP_NOTARIZE:-}" ]; then
        die "Direct release requires Developer ID, notarization and Sparkle. For a local smoke build set SIGNING_IDENTITY=- NO_SPARKLE=1 SKIP_NOTARIZE=1 together."
    else
        : "${NOTARY_PROFILE:?Set NOTARY_PROFILE to the notarytool keychain profile}"
        : "${SPARKLE_PUBLIC_KEY:?Set SPARKLE_PUBLIC_KEY to the public update key embedded in the app}"
        : "${SPARKLE_PRIVATE_KEY_FILE:?Set SPARKLE_PRIVATE_KEY_FILE to the local update signing key path}"
        if [ ! -f "$SPARKLE_PRIVATE_KEY_FILE" ] || [ ! -r "$SPARKLE_PRIVATE_KEY_FILE" ] || [ ! -s "$SPARKLE_PRIVATE_KEY_FILE" ]; then
            die "Sparkle private key must be a readable, nonempty file."
        fi
        if [ -n "${BUILD_NUMBER:-}" ] && ! [[ "$BUILD_NUMBER" =~ ^[1-9][0-9]*$ ]]; then
            die "BUILD_NUMBER must be a positive integer."
        fi
    fi
else
    : "${INSTALLER_IDENTITY:?Set INSTALLER_IDENTITY to the Mac Installer Distribution identity}"
fi

if [ "$PREFLIGHT_ONLY" = 1 ]; then
    if [ "$LOCAL_SMOKE" = 1 ]; then
        echo "Release inputs accepted: local Direct smoke (not for publication)."
    else
        echo "Release inputs accepted: $CHANNEL (credentials, certificates and notarization not yet verified)."
    fi
    exit 0
fi

"$SCRIPT_DIR/build-app.sh" "$CHANNEL"

# `sign_update` is a build artifact, so it cannot be checked before the build —
# but it can be checked before the signing and notarizing below, which are the
# slow, network-bound steps. Failing after notarization wastes an upload and
# leaves a notarized DMG with no feed.
SIGN_UPDATE=".build/artifacts/sparkle/Sparkle/bin/sign_update"
if [ "$CHANNEL" = direct ] && [ -z "${NO_SPARKLE:-}" ] && [ ! -x "$SIGN_UPDATE" ]; then
    echo "Error: sign_update not found or not executable at $SIGN_UPDATE. Build with Sparkle first (build-app.sh direct), or set NO_SPARKLE=1 for a local build with no feed." >&2
    exit 1
fi

TIMESTAMP=(--timestamp)
if [ "$SIGNING_IDENTITY" = "-" ]; then TIMESTAMP=(); fi
sign() { codesign --force --options runtime ${TIMESTAMP[@]+"${TIMESTAMP[@]}"} --sign "$SIGNING_IDENTITY" "$@"; }

xml_escape() {
    # sed evaluates the replacement literally when its ampersand is escaped;
    # Bash 5.2 treats raw ampersands in parameter substitution as the match.
    printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g' -e "s/'/\\&apos;/g"
}

if [ "$CHANNEL" = app-store ]; then
    APP=".build/app-store/Tidybyte.app"
    sign --entitlements Configuration/AppStore.entitlements "$APP"
    codesign --verify --strict --deep --verbose=2 "$APP"
    productbuild --component "$APP" /Applications --sign "$INSTALLER_IDENTITY" .build/app-store/Tidybyte.pkg
    echo "Upload .build/app-store/Tidybyte.pkg with Transporter, then submit it in App Store Connect."
    exit 0
fi

APP=".build/Tidybyte.app"
OUT=".build/direct"
VERSION="$(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$APP/Contents/Info.plist")"
if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then die "Expected a numeric major.minor.patch version."; fi
DMG_NAME="Tidybyte-$VERSION.dmg"
mkdir -p "$OUT"
# Output the candidate only after all local verification passes. Keep a
# separate work directory on the same volume for the final file moves.
WORK="$(mktemp -d "$OUT/.candidate.XXXXXXXX")"
trap 'rm -rf "$WORK"' EXIT
DMG="$WORK/$DMG_NAME"
BUILD="$(/usr/libexec/PlistBuddy -c 'Print CFBundleVersion' "$APP/Contents/Info.plist")"
if ! [[ "$BUILD" =~ ^[1-9][0-9]*$ ]]; then die "Expected a positive integer bundle build number."; fi

# Sign inside out: Sparkle's helpers, the framework, the MCP tool, then the app.
FRAMEWORK="$APP/Contents/Frameworks/Sparkle.framework"
if [ -d "$FRAMEWORK" ]; then
    sign "$FRAMEWORK/Versions/B/XPCServices/Installer.xpc"
    sign --preserve-metadata=entitlements "$FRAMEWORK/Versions/B/XPCServices/Downloader.xpc"
    sign "$FRAMEWORK/Versions/B/Autoupdate"
    sign "$FRAMEWORK/Versions/B/Updater.app"
    sign "$FRAMEWORK"
fi
sign --identifier com.sakshammittal.tidybyte.mcp "$APP/Contents/MacOS/tidybyte-mcp"
sign --entitlements Configuration/Direct.entitlements "$APP"
codesign --verify --strict --deep --verbose=2 "$APP"
if [ "$LOCAL_SMOKE" = 0 ]; then
    SIGNATURE_INFO="$(codesign -dv --verbose=4 "$APP" 2>&1)"
    grep -q '^Authority=Developer ID Application: ' <<< "$SIGNATURE_INFO" || die "App is not signed with a Developer ID Application identity."
fi

notarize() {
    if [ "$LOCAL_SMOKE" = 1 ]; then echo "Skipping notarization of $1"; return; fi
    local STATUS SUBMISSION RESULT=0
    xcrun notarytool submit "$1" --keychain-profile "$NOTARY_PROFILE" --wait --output-format plist > "$WORK/notary.plist" || RESULT=$?
    STATUS="$(/usr/libexec/PlistBuddy -c 'Print :status' "$WORK/notary.plist" 2>/dev/null || echo unknown)"
    if [ "$RESULT" != 0 ] || [ "$STATUS" != Accepted ]; then
        SUBMISSION="$(/usr/libexec/PlistBuddy -c 'Print :id' "$WORK/notary.plist" 2>/dev/null || echo unknown)"
        die "Notarization did not accept the artifact. Status: $STATUS (submission $SUBMISSION). Use notarytool log to inspect it."
    fi
}

ditto -c -k --keepParent "$APP" "$WORK/Tidybyte.zip"
notarize "$WORK/Tidybyte.zip"
if [ "$LOCAL_SMOKE" = 0 ]; then
    xcrun stapler staple "$APP"
    xcrun stapler validate "$APP"
fi
rm -f "$WORK/Tidybyte.zip"

# Disk image with an Applications shortcut.
STAGING="$WORK/image"
mkdir "$STAGING"
ditto "$APP" "$STAGING/Tidybyte.app"
ln -s /Applications "$STAGING/Applications"
rm -f "$DMG"
hdiutil create -volname Tidybyte -srcfolder "$STAGING" -ov -format UDZO "$DMG" >/dev/null
codesign --force ${TIMESTAMP[@]+"${TIMESTAMP[@]}"} --sign "$SIGNING_IDENTITY" "$DMG"
notarize "$DMG"
if [ "$LOCAL_SMOKE" = 0 ]; then
    xcrun stapler staple "$DMG"
    xcrun stapler validate "$DMG"
    codesign --verify --strict --verbose=2 "$DMG"
    hdiutil verify "$DMG"
    spctl --assess --type execute --verbose "$APP"
    spctl --assess --type open --context context:primary-signature --verbose "$DMG"
fi

# One-item Sparkle appcast for this release (inputs validated at the top,
# `sign_update` right after the build).
if [ -n "${NO_SPARKLE:-}" ]; then
    :
elif [ -n "${SPARKLE_PRIVATE_KEY_FILE:-}" ] && [ -x "$SIGN_UPDATE" ]; then
    SIGNATURE="$("$SIGN_UPDATE" --ed-key-file "$SPARKLE_PRIVATE_KEY_FILE" "$DMG")"
    URL="${DOWNLOAD_BASE_URL:-https://github.com/YORDINDIA/tidybyte/releases/download/mac-v$VERSION}/$(basename "$DMG")"
    ESC_VERSION="$(xml_escape "$VERSION")"
    ESC_BUILD="$(xml_escape "$BUILD")"
    ESC_URL="$(xml_escape "$URL")"
    ESC_PUB_DATE="$(xml_escape "$(date -R)")"
    cat > "$WORK/appcast.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0" xmlns:sparkle="http://www.andymatuschak.org/xml-namespaces/sparkle">
  <channel>
    <title>Tidybyte for Mac</title>
    <item>
      <title>Tidybyte $ESC_VERSION</title>
      <pubDate>$ESC_PUB_DATE</pubDate>
      <sparkle:version>$ESC_BUILD</sparkle:version>
      <sparkle:shortVersionString>$ESC_VERSION</sparkle:shortVersionString>
      <sparkle:minimumSystemVersion>26.0</sparkle:minimumSystemVersion>
      <enclosure url="$ESC_URL" type="application/octet-stream" $SIGNATURE/>
    </item>
  </channel>
</rss>
XML
    if command -v xmllint >/dev/null 2>&1; then
        xmllint --noout "$WORK/appcast.xml"
    fi
else
    echo "Error: no appcast written. sign_update not found or executable at $SIGN_UPDATE, or SPARKLE_PRIVATE_KEY_FILE is unset. A direct release without an appcast ships with no update feed. Set NO_SPARKLE=1 only for local testing." >&2
    exit 1
fi
# Keep unsigned smoke artifacts away from the signed-release filename.
if [ "$LOCAL_SMOKE" = 1 ]; then
    mv "$DMG" "$OUT/Tidybyte-$VERSION-local-smoke.dmg"
    echo "Local smoke only (do not publish): $OUT/Tidybyte-$VERSION-local-smoke.dmg"
    exit 0
fi

# This records the exact candidate; it is not an endorsement of a live URL or
# a substitute for a clean install and a real Sparkle update before activation.
ARCHITECTURES="$(lipo -archs "$APP/Contents/MacOS/Tidybyte")"
[ "$ARCHITECTURES" = arm64 ] || die "Direct release must target Apple silicon (arm64)."
COMMIT="$(git rev-parse --verify HEAD 2>/dev/null || echo unknown)"
SOURCE_STATE=unknown
if [ "$COMMIT" != unknown ]; then
    SOURCE_STATE=clean
    [ -z "$(git status --porcelain --untracked-files=normal)" ] || SOURCE_STATE=dirty
fi
DMG_SHA="$(shasum -a 256 "$DMG")"
DMG_SHA="${DMG_SHA%% *}"
printf '%s  %s\n' "$DMG_SHA" "$DMG_NAME" > "$WORK/$DMG_NAME.sha256"
printf 'commit=%s\nsource_state=%s\nversion=%s\nbuild=%s\narchitectures=%s\nsha256=%s\n' \
    "$COMMIT" "$SOURCE_STATE" "$VERSION" "$BUILD" "$ARCHITECTURES" "$DMG_SHA" > "$WORK/$DMG_NAME.receipt"
mv "$DMG" "$OUT/$DMG_NAME"
mv "$WORK/appcast.xml" "$OUT/appcast.xml"
mv "$WORK/$DMG_NAME.sha256" "$OUT/$DMG_NAME.sha256"
mv "$WORK/$DMG_NAME.receipt" "$OUT/$DMG_NAME.receipt"
echo "Verified release candidate (not published): $OUT/$DMG_NAME"
echo "SHA-256 and build receipt: $OUT/$DMG_NAME.sha256 and $OUT/$DMG_NAME.receipt"
