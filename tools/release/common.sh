# Shared by the release scripts (packaging §3.4). Sourced, never run. No `set -x`: never echo anything that may
# hold a secret (the signing passwords live only in the environment of the Gradle process).

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DIST="$ROOT/dist"
# Overridable only so that tests can substitute stubs.
RELEASE_TOOL="${RELEASE_TOOL:-$ROOT/tools/release/build/install/release-tool/bin/release-tool}"
UPDATE_SIGNER="${UPDATE_SIGNER:-$ROOT/tools/update-signer/build/install/update-signer/bin/update-signer}"

die() {
  echo "error: $*" >&2
  exit 1
}

# Validates MAJOR.MINOR.PATCH (parts 0..99, no leading zeros) and sets VERSION and VERSION_CODE.
parse_version() {
  [[ $# -eq 1 ]] || die "usage: $(basename "$0") <x.y.z>"
  [[ "$1" =~ ^(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$ ]] || die "version must be MAJOR.MINOR.PATCH (0..99)"
  VERSION="$1"
  VERSION_CODE=$((BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3]))
  APK="telvy-$VERSION.apk"
  DMG="Telvy-$VERSION-arm64.dmg"
  MAPPING="telvy-$VERSION-mapping.txt"
}

# Gradle never keeps a daemon alive after a release step (passwords must not outlive the build).
gradle() {
  (cd "$ROOT" && ./gradlew --no-daemon "$@")
}
