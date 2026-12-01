#!/usr/bin/env bash
# packaging §3.4 / §8 step 9: publishes v<x.y.z> from dist/ as the latest GitHub release.
#   Refuses unless `update-signer verify --embedded --artifacts dist` passes and SHA256SUMS matches, and if v<x.y.z>
#   is already a published (non-draft) release. Uploads into a draft: artifacts → SHA256SUMS → telvy-update.json →
#   telvy-update.json.sig (last), then publishes the draft as latest and runs release-tool verify-public.
# --dry-run: runs every check but only prints the gh commands that would change the release.
set -euo pipefail
source "$(dirname "$0")/common.sh"

dry_run=false
if [[ "${1:-}" == "--dry-run" ]]; then
  dry_run=true
  shift
fi
parse_version "$@"
TAG="v$VERSION"
REPO="vlad-dexcom/Telvy"

# Prints the command shell-quoted (copy-pasteable); runs it unless --dry-run.
change() {
  printf '+'
  printf ' %q' "$@"
  printf '\n'
  if [[ "$dry_run" == false ]]; then
    "$@"
  fi
}

cd "$ROOT"
[[ -x "$RELEASE_TOOL" && -x "$UPDATE_SIGNER" ]] || die "build the tools first (tools/release/manifest.sh $VERSION)"
for file in "$APK" "$DMG" "$MAPPING" SHA256SUMS telvy-update.json telvy-update.json.sig; do
  [[ -f "dist/$file" ]] || die "dist/$file is missing"
done

"$UPDATE_SIGNER" verify --embedded --manifest dist/telvy-update.json --sig dist/telvy-update.json.sig \
  --artifacts dist || die "update-signer verify --embedded failed: not publishing"
"$RELEASE_TOOL" checksums --dir dist --verify dist/SHA256SUMS || die "SHA256SUMS does not match dist/: not publishing"

if state="$(gh release view "$TAG" --repo "$REPO" --json isDraft --jq .isDraft 2>/dev/null)"; then
  [[ "$state" == "true" ]] || die "release $TAG is already published: never re-use a version (docs/release.md)"
else
  change gh release create "$TAG" --repo "$REPO" --draft --verify-tag --title "Telvy $VERSION" \
    --notes-file "tools/release/notes/$VERSION.en.txt"
fi

# Order matters: an app must never see a manifest whose artifacts are not downloadable yet.
change gh release upload "$TAG" --repo "$REPO" --clobber "dist/$APK" "dist/$DMG" "dist/$MAPPING"
change gh release upload "$TAG" --repo "$REPO" --clobber dist/SHA256SUMS
change gh release upload "$TAG" --repo "$REPO" --clobber dist/telvy-update.json
change gh release upload "$TAG" --repo "$REPO" --clobber dist/telvy-update.json.sig
change gh release edit "$TAG" --repo "$REPO" --draft=false --latest

# Anonymous download of the published release (no GitHub credentials in the environment).
change env -u GH_TOKEN -u GITHUB_TOKEN "$RELEASE_TOOL" verify-public --version "$VERSION" --dist dist
