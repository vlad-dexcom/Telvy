#!/usr/bin/env bash
# designsystem-v2 §3.3: reproducible, developer-only font build. Never run by Gradle.
# Downloads the pinned upstream artefacts, verifies their SHA-256, instances Manrope (static wght 600/700/800),
# subsets all six files to Latin + Cyrillic and writes them to ../src/commonMain/composeResources/font/.
# Afterwards update fonts.lock with the printed hashes; FontIntegrityTest (AC-10) checks them on every prePr.
set -euo pipefail

INTER_URL="https://github.com/rsms/inter/releases/download/v4.1/Inter-4.1.zip"
INTER_SHA256="9883fdd4a49d4fb66bd8177ba6625ef9a64aa45899767dde3d36aa425756b11e"
MANROPE_COMMIT="b31870aff700ab7a1d74fa0c6887d95beb9e0037"
MANROPE_URL="https://raw.githubusercontent.com/google/fonts/${MANROPE_COMMIT}/ofl/manrope/Manrope%5Bwght%5D.ttf"
MANROPE_SHA256="3ae11c49db0455a3cc33e37d380f20fdb8c7f8b41dc07625c177e3d87a9d6ae6"
MANROPE_OFL_URL="https://raw.githubusercontent.com/google/fonts/${MANROPE_COMMIT}/ofl/manrope/OFL.txt"
MANROPE_OFL_SHA256="58172e0c0fac2cda8a37b348164bb55e44b0e69051e557e92b1d3f6910141f7b"
FONTTOOLS_WHEEL="fonttools==4.69.1"
FONTTOOLS_WHEEL_SHA256="20e9dfac71694d9eeae48bb53c877bdf43b914794d69a769940728a1929cc835"

UNICODES="U+0020-017F,U+0400-045F,U+0490-0491,U+2010-2027,U+2030-203A,U+00D7,U+2116,U+20AC,U+20BD,U+2122,U+2190-2193,U+2212"
FEATURES="kern,liga,calt,tnum,case"

here="$(cd "$(dirname "$0")" && pwd)"
out="$here/../src/commonMain/composeResources/font"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# Fixed head.modified timestamp, so the instancer output is byte-for-byte reproducible.
export SOURCE_DATE_EPOCH=1700000000

verify() { echo "$2  $1" | shasum -a 256 -c - >/dev/null || { echo "SHA-256 mismatch: $1" >&2; exit 1; }; }

python3 -m venv "$work/venv"
echo "$FONTTOOLS_WHEEL --hash=sha256:$FONTTOOLS_WHEEL_SHA256" > "$work/requirements.txt"
"$work/venv/bin/pip" install --quiet --disable-pip-version-check --only-binary=:all: --no-deps --require-hashes -r "$work/requirements.txt"
ft="$work/venv/bin/fonttools"

curl -fsSL -o "$work/Inter-4.1.zip" "$INTER_URL" && verify "$work/Inter-4.1.zip" "$INTER_SHA256"
curl -fsSL -o "$work/Manrope.ttf" "$MANROPE_URL" && verify "$work/Manrope.ttf" "$MANROPE_SHA256"
curl -fsSL -o "$work/Manrope-OFL.txt" "$MANROPE_OFL_URL" && verify "$work/Manrope-OFL.txt" "$MANROPE_OFL_SHA256"
unzip -q -j "$work/Inter-4.1.zip" LICENSE.txt extras/ttf/Inter-Regular.ttf extras/ttf/Inter-SemiBold.ttf \
    extras/ttf/Inter-Bold.ttf -d "$work"

cp "$work/LICENSE.txt" "$here/Inter-OFL.txt"
cp "$work/Manrope-OFL.txt" "$here/Manrope-OFL.txt"

for weight in 600 700 800; do
    "$ft" varLib.instancer --quiet --static --update-name-table "$work/Manrope.ttf" "wght=$weight" -o "$work/Manrope-$weight.ttf"
done

subset() {
    "$ft" subset "$1" --output-file="$out/$2" --unicodes="$UNICODES" --layout-features="$FEATURES" \
        --name-IDs='*' --name-languages='*' --name-legacy --notdef-outline --no-hinting
}

mkdir -p "$out"
subset "$work/Inter-Regular.ttf" inter_regular.ttf
subset "$work/Inter-SemiBold.ttf" inter_semibold.ttf
subset "$work/Inter-Bold.ttf" inter_bold.ttf
subset "$work/Manrope-600.ttf" manrope_semibold.ttf
subset "$work/Manrope-700.ttf" manrope_bold.ttf
subset "$work/Manrope-800.ttf" manrope_extrabold.ttf

cd "$out"
for f in *.ttf; do
    printf '%s %s %s\n' "$f" "$(shasum -a 256 "$f" | cut -d' ' -f1)" "$(wc -c < "$f" | tr -d ' ')"
done
echo "total bytes: $(cat ./*.ttf | wc -c | tr -d ' ') (budget 524288)"
