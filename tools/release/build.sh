#!/usr/bin/env bash
# packaging §3.4 / §8 step 5: builds the release assets of v<x.y.z> into dist/ and checks them.
#   preflight → clean build (fullRelease APK, arm64 DMG) → dist/ with the exact asset names → check-apk, check-dmg
#   → SHA256SUMS.
# The release keystore comes from TELVY_RELEASE_* environment variables (injected inline, see
# docs/release-keys.ru.md) or local.properties; this script never reads or prints them.
set -euo pipefail
source "$(dirname "$0")/common.sh"
parse_version "$@"

[[ "$(uname -s)" == Darwin && "$(uname -m)" == arm64 ]] || die "releases are built on an Apple Silicon Mac"

gradle -q clean :tools:release:installDist
"$RELEASE_TOOL" preflight --version "$VERSION"

rm -rf "$DIST"
mkdir -p "$DIST"

gradle :app:android:assembleFullRelease :app:desktop:packageDmg

apk_dir="$ROOT/app/android/build/outputs/apk/full/release"
[[ -f "$apk_dir/android-full-release.apk" ]] ||
  die "no signed APK in $apk_dir (release signing not configured? see docs/release-keys.ru.md)"
dmgs=("$ROOT"/app/desktop/build/compose/binaries/main/dmg/*.dmg)
[[ ${#dmgs[@]} -eq 1 && -f "${dmgs[0]}" ]] || die "expected exactly one DMG, found ${#dmgs[@]}"

cp "$apk_dir/android-full-release.apk" "$DIST/$APK"
cp "${dmgs[0]}" "$DIST/$DMG"
cp "$ROOT/app/android/build/outputs/mapping/fullRelease/mapping.txt" "$DIST/$MAPPING"

cd "$ROOT"
"$RELEASE_TOOL" check-apk --apk "dist/$APK" --version "$VERSION" \
  --expected-cert-file tools/release/apk-signer-sha256.txt
"$RELEASE_TOOL" check-dmg --dmg "dist/$DMG" --version "$VERSION"
"$RELEASE_TOOL" checksums --dir dist --out dist/SHA256SUMS

echo "dist/ is ready for v$VERSION; next: tools/release/manifest.sh $VERSION"
