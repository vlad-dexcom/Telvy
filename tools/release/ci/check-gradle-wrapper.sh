#!/usr/bin/env bash
# release-ci §3.2 / §4.2: before any job runs ./gradlew, checks gradle/wrapper/gradle-wrapper.jar against the official
# SHA-256 published by services.gradle.org for the Gradle version pinned in gradle-wrapper.properties. The distribution
# itself is checked by Gradle through distributionSha256Sum (required here).
set -euo pipefail
cd "$(dirname "$0")/../../.."

die() {
  echo "error: $*" >&2
  exit 1
}

properties=gradle/wrapper/gradle-wrapper.properties
url="$(sed -n 's/^distributionUrl=//p' "$properties" | tr -d '\r')"
[[ "$url" =~ ^https\\://services\.gradle\.org/distributions/gradle-([0-9]+\.[0-9]+(\.[0-9]+)?)-(bin|all)\.zip$ ]] ||
  die "unexpected distributionUrl in $properties"
version="${BASH_REMATCH[1]}"
grep -Eq '^distributionSha256Sum=[0-9a-f]{64}$' "$properties" || die "$properties has no distributionSha256Sum"

expected="$(curl --fail --silent --show-error --location --proto '=https' --tlsv1.2 --max-time 60 \
  "https://services.gradle.org/distributions/gradle-$version-wrapper.jar.sha256")"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || die "services.gradle.org returned no SHA-256 for the $version wrapper"
if command -v sha256sum >/dev/null; then
  actual="$(sha256sum gradle/wrapper/gradle-wrapper.jar | cut -d' ' -f1)"
else
  actual="$(shasum -a 256 gradle/wrapper/gradle-wrapper.jar | cut -d' ' -f1)"
fi
[[ "$actual" == "$expected" ]] || die "gradle-wrapper.jar is not the official Gradle $version wrapper"
echo "gradle-wrapper.jar OK: official Gradle $version wrapper ($actual)"
