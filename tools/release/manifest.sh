#!/usr/bin/env bash
# packaging §3.4 / §8 step 6: writes dist/telvy-update.json for v<x.y.z> from the checked assets in dist/.
# Signing is a separate, manual step (update-signer sign, passphrase typed; docs/release.md).
# --prebuilt (release-ci §3.3, the CI `sign` job): never runs Gradle; uses RELEASE_TOOL/UPDATE_SIGNER as given.
set -euo pipefail
source "$(dirname "$0")/common.sh"

prebuilt=false
if [[ "${1:-}" == "--prebuilt" ]]; then
  prebuilt=true
  shift
fi
parse_version "$@"

for file in "$APK" "$DMG" SHA256SUMS; do
  [[ -f "$DIST/$file" ]] || die "dist/$file is missing: run tools/release/build.sh $VERSION first"
done
pin="$(tr -d '\n' < "$ROOT/tools/release/apk-signer-sha256.txt")"
[[ "$pin" =~ ^[0-9a-f]{64}$ ]] || die "tools/release/apk-signer-sha256.txt is malformed"

if [[ "$prebuilt" == true ]]; then
  [[ -x "$RELEASE_TOOL" && -x "$UPDATE_SIGNER" ]] || die "--prebuilt needs executable RELEASE_TOOL and UPDATE_SIGNER"
else
  gradle -q :tools:update-signer:installDist :tools:release:installDist
fi
cd "$ROOT"
"$RELEASE_TOOL" checksums --dir dist --verify dist/SHA256SUMS
"$UPDATE_SIGNER" manifest --version "$VERSION" \
  --notes-en "tools/release/notes/$VERSION.en.txt" --notes-ru "tools/release/notes/$VERSION.ru.txt" \
  --artifact "android:apk:universal:dist/$APK" \
  --artifact "macos:dmg:arm64:dist/$DMG" \
  --apk-package tv.telvy --apk-version-code "$VERSION_CODE" --apk-cert-sha256 "$pin" \
  --out dist/telvy-update.json

if [[ "$prebuilt" == false ]]; then
  echo "Wrote dist/telvy-update.json. Read it, then sign:"
  echo "  $UPDATE_SIGNER sign --key ~/Workspace/Keystores/telvy-update.key --manifest dist/telvy-update.json"
fi
