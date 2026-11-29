#!/usr/bin/env bash
# Builds libmpv for macOS with Xcode command line tools + meson/ninja/nasm/pkg-config (e.g. from Homebrew).
# Usage: tools/libmpv/build-macos.sh arm64|x86_64 [workdir]
# Output: <workdir>/out/libmpv-macos-<arch>.tar.gz (libmpv.2.dylib + licenses + SOURCES.lock) and its SHA-256/size.
set -euo pipefail

ARCH="${1:?arm64 or x86_64}"
case "$ARCH" in
    arm64) TARGET=macos-arm64 CPU=aarch64 ;;
    x86_64) TARGET=macos-x64 CPU=x86_64 ;;
    *) echo "unsupported arch $ARCH" >&2 && exit 1 ;;
esac
WORK="${2:-$PWD/build/libmpv-$TARGET}"
export MACOSX_DEPLOYMENT_TARGET=11.0
export CFLAGS="-arch $ARCH" CXXFLAGS="-arch $ARCH" OBJCFLAGS="-arch $ARCH" LDFLAGS="-arch $ARCH"

MESON_CROSS=()
if [ "$(uname -m)" != "$ARCH" ]; then
    mkdir -p "$WORK"
    cat >"$WORK/cross.ini" <<EOF
[binaries]
c = ['clang', '-arch', '$ARCH']
cpp = ['clang++', '-arch', '$ARCH']
objc = ['clang', '-arch', '$ARCH']
objcpp = ['clang++', '-arch', '$ARCH']
ar = 'ar'
strip = 'strip'
pkg-config = 'pkg-config'
[host_machine]
system = 'darwin'
cpu_family = '$CPU'
cpu = '$CPU'
endian = 'little'
EOF
    MESON_CROSS=(--cross-file="$WORK/cross.ini")
fi

# mpv 0.42 needs Swift whenever cocoa is on (clipboard-mac.m); cocoa is required for the videotoolbox GL interop.
# Secure Transport uses the system keychain trust store; patch 0001 pins TLS >= 1.2.
FF_TARGET_ARGS=(--arch="$CPU" --target-os=darwin --cc="clang -arch $ARCH" --extra-ldflags="-arch $ARCH"
    --enable-securetransport --enable-videotoolbox --enable-hwaccel=h264_videotoolbox,vp9_videotoolbox,av1_videotoolbox)
if [ "$(uname -m)" != "$ARCH" ]; then FF_TARGET_ARGS+=(--enable-cross-compile); fi
MPV_OS_ARGS=(-Dcocoa=enabled -Dgl-cocoa=enabled -Dvideotoolbox-gl=enabled -Dcoreaudio=enabled -Daudiounit=disabled
    -Davfoundation=disabled -Dswift-build=enabled -Dmacos-cocoa-cb=disabled -Dmacos-media-player=disabled
    -Dmacos-touchbar=disabled -Dvideotoolbox-pl=disabled "-Dswift-flags=-target $ARCH-apple-macos$MACOSX_DEPLOYMENT_TARGET")

# shellcheck source=common.sh
. "$(dirname "$0")/common.sh"

step build_dav1d
step build_freetype
step build_fribidi
step build_harfbuzz
step build_libass -Dfontconfig=disabled -Ddirectwrite=disabled -Dcoretext=enabled
step build_libplacebo
step build_ffmpeg
step build_mpv

cp "$PREFIX/lib/libmpv.2.dylib" "$OUT/libmpv.2.dylib"
install_name_tool -id @loader_path/libmpv.2.dylib "$OUT/libmpv.2.dylib"
strip -x "$OUT/libmpv.2.dylib"
codesign --force --sign - "$OUT/libmpv.2.dylib" # ad-hoc; `packaging` re-signs with the team ID
# Only system libraries/frameworks may remain as dependents (line 2 is the install name itself).
if otool -L "$OUT/libmpv.2.dylib" | tail -n +3 | grep -vE '^\s*(/usr/lib/|/System/Library/)'; then
    echo "non-system dependency found" >&2
    exit 1
fi
write_licenses
package
