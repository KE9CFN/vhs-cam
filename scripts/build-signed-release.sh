#!/usr/bin/env bash
set -euo pipefail

readonly EXPECTED_CERT_SHA256='99a2a8e3a80a31bef3d9e55de4b7dd3d1ed6914601dc11af14faf96f6c20746f'
readonly EXPECTED_PACKAGE='cat.alysis.vhscam'
readonly PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
readonly DEFAULT_KEYSTORE='/data/crqpt/toolchains/keys/vhscam-upload.jks'
readonly DEFAULT_PASSWORD_FILE='/data/crqpt/toolchains/keys/vhscam-upload.pass'

fail() { printf 'error: %s\n' "$*" >&2; exit 1; }
sdk_from_local_properties() {
  sed -n 's/^sdk\.dir=//p' "$PROJECT_ROOT/local.properties" 2>/dev/null | sed 's#\\:#:#g' | head -n 1
}

SDK_ROOT="${VHSCAM_ANDROID_SDK:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}}"
[[ -n "$SDK_ROOT" ]] || SDK_ROOT="$(sdk_from_local_properties || true)"
[[ -n "$SDK_ROOT" && -d "$SDK_ROOT/build-tools" ]] || fail 'Android SDK with build-tools is required.'
BUILD_TOOLS_VERSION="$(printf '%s\n' "$SDK_ROOT"/build-tools/*/ | sed 's#/$##' | sort -V | tail -n 1 | xargs basename)"
readonly AAPT2="$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION/aapt2"
readonly APKSIGNER="$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION/apksigner"
readonly ZIPALIGN="$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION/zipalign"
[[ -x "$AAPT2" && -x "$APKSIGNER" && -x "$ZIPALIGN" ]] || fail 'Newest Android build-tools lacks aapt2, apksigner, or zipalign.'

KEYSTORE="${VHSCAM_KEYSTORE:-$DEFAULT_KEYSTORE}"
PASSWORD_FILE="${VHSCAM_KEYSTORE_PASS_FILE:-$DEFAULT_PASSWORD_FILE}"
OUTPUT_DIR="${VHSCAM_RELEASE_OUTPUT_DIR:-$PROJECT_ROOT/app/build/outputs/apk/release}"
[[ -r "$KEYSTORE" ]] || fail "Keystore is unreadable: $KEYSTORE"
[[ -r "$PASSWORD_FILE" ]] || fail "Password file is unreadable: $PASSWORD_FILE"

if [[ "${VHSCAM_SKIP_BUILD:-}" != '1' ]]; then
  (cd "$PROJECT_ROOT" && ./gradlew assembleRelease)
fi
UNSIGNED_APK="$PROJECT_ROOT/app/build/outputs/apk/release/app-release-unsigned.apk"
[[ -f "$UNSIGNED_APK" ]] || fail "Unsigned release APK not found: $UNSIGNED_APK"
badging="$($AAPT2 dump badging "$UNSIGNED_APK")"
package_name="$(printf '%s\n' "$badging" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
version_code="$(printf '%s\n' "$badging" | sed -n "s/^package:.*versionCode='\([^']*\)'.*/\1/p" | head -n 1)"
version_name="$(printf '%s\n' "$badging" | sed -n "s/^package:.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
[[ "$package_name" == "$EXPECTED_PACKAGE" ]] || fail "Package mismatch: expected $EXPECTED_PACKAGE, got ${package_name:-missing}."
[[ -n "$version_code" && -n "$version_name" ]] || fail 'APK badging lacks version information.'

mkdir -p "$OUTPUT_DIR"
OUTPUT_APK="$OUTPUT_DIR/vhs-cam-$version_name-signed.apk"
ALIGNED_APK="$(mktemp "$OUTPUT_DIR/.vhscam-aligned.XXXXXX.apk")"
SIGNED_APK="$(mktemp "$OUTPUT_DIR/.vhscam-signed.XXXXXX.apk")"
cleanup() { rm -f "$ALIGNED_APK" "$SIGNED_APK"; }
trap cleanup EXIT
"$ZIPALIGN" -f -p 4 "$UNSIGNED_APK" "$ALIGNED_APK"
"$ZIPALIGN" -c -p 4 "$ALIGNED_APK" || fail 'zipalign verification failed.'
"$APKSIGNER" sign --v4-signing-enabled false --ks "$KEYSTORE" --ks-pass "file:$PASSWORD_FILE" --out "$SIGNED_APK" "$ALIGNED_APK"
"$APKSIGNER" verify --print-certs "$SIGNED_APK" >/dev/null || fail 'apksigner verification failed.'
cert_sha256="$($APKSIGNER verify --print-certs "$SIGNED_APK" | sed -n 's/.*certificate SHA-256 digest: //p' | tr '[:upper:]' '[:lower:]' | sort -u)"
[[ "$cert_sha256" == "$EXPECTED_CERT_SHA256" ]] || fail "Certificate mismatch: expected $EXPECTED_CERT_SHA256, got ${cert_sha256:-missing}."
"$ZIPALIGN" -c -p 4 "$SIGNED_APK" || fail 'zipalign verification failed after signing.'
mv -f "$SIGNED_APK" "$OUTPUT_APK"
size_bytes="$(stat -c '%s' "$OUTPUT_APK")"
sha256="$(sha256sum "$OUTPUT_APK" | cut -d ' ' -f 1)"
printf 'path=%s\nsize=%s\nsha256=%s\ncert=%s\npackage=%s\nversionCode=%s\nversionName=%s\n' \
  "$OUTPUT_APK" "$size_bytes" "$sha256" "$cert_sha256" "$package_name" "$version_code" "$version_name"
