#!/usr/bin/env bash
# release-ci §3.2 / AC-9(b): the `sign` job's check of its input artifacts. Fails unless every <file> exists and its
# SHA-256 equals the <sha256> the producing job printed as a job output (which the artifact store cannot change).
#   verify-inputs.sh <file> <sha256> [<file> <sha256> ...]
set -euo pipefail

die() {
  echo "error: $*" >&2
  exit 1
}

sha256() {
  if command -v sha256sum >/dev/null; then
    sha256sum -- "$1" | cut -d' ' -f1
  else
    shasum -a 256 -- "$1" | cut -d' ' -f1
  fi
}

[[ $# -gt 0 && $(($# % 2)) -eq 0 ]] || die "usage: $(basename "$0") <file> <sha256> [<file> <sha256> ...]"
failures=0
while [[ $# -gt 0 ]]; do
  file="$1"
  expected="$2"
  shift 2
  if [[ ! "$expected" =~ ^[0-9a-f]{64}$ ]]; then
    echo "FAILED: $file: the expected SHA-256 is missing or malformed" >&2
    failures=$((failures + 1))
  elif [[ ! -f "$file" ]]; then
    echo "FAILED: $file: missing" >&2
    failures=$((failures + 1))
  elif [[ "$(sha256 "$file")" != "$expected" ]]; then
    echo "FAILED: $file: SHA-256 differs from the producing job's output" >&2
    failures=$((failures + 1))
  else
    echo "OK: $file $expected"
  fi
done
[[ $failures -eq 0 ]] || die "$failures input artifact(s) failed the check: not signing"
