#!/usr/bin/env bash
# Builds libmpv for windows-x64 with MinGW-w64 inside Dockerfile.windows. Usage from the repo root:
#   docker build -t telvy-libmpv-windows -f tools/libmpv/Dockerfile.windows tools/libmpv
#   docker run --rm -v "$PWD/tools/libmpv:/recipe:ro" -v "$PWD/build/libmpv-windows:/work" \
#       telvy-libmpv-windows /recipe/build-windows.sh
# Output: /work/out/libmpv-windows-x64.tar.gz (libmpv-2.dll + licenses + SOURCES.lock) and its SHA-256/size.
#
# TLS for live HLS: Schannel (Windows certificate store); patch 0002 restricts it to TLS 1.2/1.3.
set -euo pipefail

TARGET=windows-x64
WORK="${WORK:-/work}"
HOST=x86_64-w64-mingw32
mkdir -p "$WORK"
cat >"$WORK/cross.ini" <<EOF
[binaries]
c = '$HOST-gcc-win32'
cpp = '$HOST-g++-win32'
ar = '$HOST-ar'
strip = '$HOST-strip'
windres = '$HOST-windres'
pkg-config = 'pkg-config'
[host_machine]
system = 'windows'
cpu_family = 'x86_64'
cpu = 'x86_64'
endian = 'little'
EOF
MESON_CROSS=(--cross-file="$WORK/cross.ini")
FF_TARGET_ARGS=(--enable-cross-compile --target-os=mingw32 --arch=x86_64 --cross-prefix="$HOST-"
    --cc="$HOST-gcc-win32" --cxx="$HOST-g++-win32" --enable-w32threads --enable-schannel
    --enable-d3d11va --enable-dxva2
    --enable-hwaccel=h264_d3d11va,h264_d3d11va2,vp9_d3d11va,vp9_d3d11va2,av1_d3d11va,av1_d3d11va2,h264_dxva2,vp9_dxva2,av1_dxva2)
MPV_OS_ARGS=(-Dwasapi=enabled -Dd3d11=enabled -Dd3d-hwaccel=enabled -Dgl-win32=enabled -Dgl-dxinterop=enabled
    -Degl-angle=disabled -Degl-angle-lib=disabled -Degl-angle-win32=disabled -Ddirect3d=disabled
    -Dwin32-smtc=disabled -Dspirv-cross=disabled -Dshaderc=disabled
    -Dc_link_args=-static-libgcc -Dcpp_link_args=-static-libstdc++)
export PKG_CONFIG_SYSROOT_DIR=""

# shellcheck source=common.sh
. "$(dirname "$0")/common.sh"

step build_dav1d
step build_freetype
step build_fribidi
step build_harfbuzz
step build_libass -Dfontconfig=disabled -Ddirectwrite=enabled -Dcoretext=disabled
step build_libplacebo
step build_ffmpeg
step build_mpv

cp "$PREFIX/bin/libmpv-2.dll" "$OUT/libmpv-2.dll"
"$HOST-strip" --strip-unneeded "$OUT/libmpv-2.dll"
# Only Windows system DLLs may be imported (no libgcc/libstdc++/winpthread/third-party DLLs).
if "$HOST-objdump" -p "$OUT/libmpv-2.dll" | sed -n 's/.*DLL Name: //p' |
    grep -viE '^(kernel32|user32|gdi32|advapi32|shell32|ole32|oleaut32|shlwapi|ws2_32|bcrypt|crypt32|secur32|ncrypt|winmm|avrt|dwmapi|version|uuid|d3d11|dxgi|d3d9|dxva2|opengl32|dwrite|usp10|msvcrt|ntdll|api-ms-win-[a-z0-9-]+|imm32|comctl32|comdlg32|uxtheme|setupapi|mfplat|propsys|powrprof|shcore|mf|mfuuid|mfreadwrite|winhttp|userenv)\.dll$'; then
    echo "unexpected DLL dependency" >&2
    exit 1
fi
write_licenses
package
