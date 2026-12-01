#!/usr/bin/env bash
# packaging §3.4 / §8 step 6: writes dist/telvy-update.json for v<x.y.z> from the checked assets in dist/.
# Signing is a separate, manual step (update-signer sign, passphrase typed; docs/release.md).
set -euo pipefail
source "$(dirname "$0")/common.sh"
parse_version "$@"

for file in "$APK" "$DMG" SHA256SUMS; do
  [[ -f "$DIST/$file" ]] || die "dist/$file is missing: run tools/release/build.sh $VERSION first"
done
pin="$(tr -d '\n' < "$ROOT/tools/release/apk-signer-sha256.txt")"
[[ "$pin" =~ ^[0-9a-f]{64}$ ]] || die "tools/release/apk-signer-sha256.txt is malformed"

gradle -q :tools:update-signer:installDist :tools:release:installDist
cd "$ROOT"
"$RELEASE_TOOL" checksums --dir dist --verify dist/SHA256SUMS
"$UPDATE_SIGNER" manifest --version "$VERSION" \
  --notes-en "tools/release/notes/$VERSION.en.txt" --notes-ru "tools/release/notes/$VERSION.ru.txt" \
  --artifact "android:apk:universal:dist/$APK" \
  --artifact "macos:dmg:arm64:dist/$DMG" \
  --apk-package tv.telvy --apk-version-code "$VERSION_CODE" --apk-cert-sha256 "$pin" \
  --out dist/telvy-update.json

echo "Wrote dist/telvy-update.json. Read it, then sign:"
echo "  $UPDATE_SIGNER sign --key ~/Workspace/Keystores/telvy-update.key --manifest dist/telvy-update.json"
