#!/usr/bin/env bash
# Builds libmpv for linux-x64 inside Dockerfile.linux (glibc 2.31 baseline). Usage from the repo root:
#   docker build --platform linux/amd64 -t telvy-libmpv-linux -f tools/libmpv/Dockerfile.linux tools/libmpv
#   docker run --rm --platform linux/amd64 -v "$PWD/tools/libmpv:/recipe:ro" -v "$PWD/build/libmpv-linux:/work" \
#       telvy-libmpv-linux /recipe/build-linux.sh
# Output: /work/out/libmpv-linux-x64.tar.gz (libmpv.so.2 + licenses + SOURCES.lock) and its SHA-256/size.
#
# TLS for live HLS: OpenSSL 3.5 LTS, static, TLS 1.2+ only (no-ssl3/no-tls1/no-tls1_1); certificates are verified
# against the distro CA bundle passed at runtime as `tls-ca-file` (MpvOptions.linuxCaBundle).
set -euo pipefail

TARGET=linux-x64
WORK="${WORK:-/work}"
MESON_CROSS=()
FF_TARGET_ARGS=(--enable-openssl --enable-vaapi --enable-hwaccel=h264_vaapi,vp9_vaapi,av1_vaapi
    --extra-libs="-lpthread -ldl")
# Linux system libraries only: ALSA/PulseAudio clients and VA-API (drivers must match the system, decision 6).
MPV_OS_ARGS=(-Dalsa=enabled -Dpulse=enabled -Dpipewire=disabled -Dvaapi=enabled -Dvaapi-drm=enabled
    -Dvaapi-x11=disabled -Dvaapi-wayland=disabled -Dx11=disabled -Dwayland=disabled -Degl=disabled
    -Ddrm=enabled -Dgbm=disabled -Ddmabuf-wayland=disabled -Dvdpau=disabled -Dxv=disabled
    -Dc_link_args=-static-libgcc -Dcpp_link_args=-static-libstdc++)

# shellcheck source=common.sh
. "$(dirname "$0")/common.sh"

build_openssl() {
    local dir
    dir="$(fetch openssl)"
    (cd "$dir" && ./Configure linux-x86_64 --prefix="$PREFIX" --libdir=lib --openssldir=/etc/ssl \
        no-shared no-tests no-docs no-apps no-ssl3 no-tls1 no-tls1_1 no-dtls no-engine no-module -fPIC &&
        make -j"$JOBS" >/dev/null && make install_sw >/dev/null)
}

step build_openssl
step build_dav1d
step build_freetype
step build_fribidi
step build_harfbuzz
step build_libass -Dfontconfig=disabled -Ddirectwrite=disabled -Dcoretext=disabled
step build_libplacebo
step build_ffmpeg
step build_mpv

cp -L "$PREFIX/lib/libmpv.so.2" "$OUT/libmpv.so.2"
strip --strip-unneeded "$OUT/libmpv.so.2"
# Only these system libraries may be NEEDED (everything else is linked statically).
ALLOWED='^(libc|libm|libdl|libpthread|librt|libasound|libpulse|libva|libva-drm|libdrm|ld-linux-x86-64)\.so'
if readelf -d "$OUT/libmpv.so.2" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p' | grep -vE "$ALLOWED"; then
    echo "unexpected shared library dependency" >&2
    exit 1
fi
# glibc baseline check: no symbol newer than GLIBC_2.31.
if objdump -T "$OUT/libmpv.so.2" | grep -oE 'GLIBC_[0-9.]+' | sort -uV | tail -1 | grep -qvE 'GLIBC_2\.([0-9]|[12][0-9]|3[01])$'; then
    echo "glibc symbol newer than 2.31" >&2
    exit 1
fi
write_licenses
package
