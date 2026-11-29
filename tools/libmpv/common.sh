#!/usr/bin/env bash
# Shared build steps for the Telvy libmpv natives. Sourced by build-macos.sh / build-linux.sh / build-windows.sh.
#
# Result: ONE shared library (libmpv) with every dependency linked statically, so the natives directory contains
# libmpv only and its dependents are system libraries (spec player-mpv §3.6, §7 decision 6).
#
# Required variables (set by the per-OS script):
#   TARGET          windows-x64 | macos-arm64 | macos-x64 | linux-x64
#   WORK            scratch directory (sources, build trees, prefix)
#   MESON_CROSS     array: meson --cross-file argument (empty for native builds)
#   FF_TARGET_ARGS  array: extra ffmpeg configure args (cross compile, target os, TLS backend, hwaccels)
#   MPV_OS_ARGS     array: extra mpv meson args (per-OS outputs/hwdec)
set -euo pipefail
unset CPPFLAGS CPATH C_INCLUDE_PATH LIBRARY_PATH # hermetic: nothing from the developer environment

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="$WORK/src"
BUILD="$WORK/build"
PREFIX="$WORK/prefix"
OUT="$WORK/out/$TARGET"
mkdir -p "$SRC" "$BUILD" "$PREFIX" "$OUT"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
JOBS="${JOBS:-$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)}"

sha256_of() {
    if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi
}

size_of() { wc -c <"$1" | tr -d ' '; }

# fetch <name>: downloads (if needed) and verifies SHA-256 + size from sources.lock BEFORE extracting.
fetch() {
    local name="$1" line version sha size url file dir
    line="$(grep -E "^$name " "$HERE/sources.lock")" || { echo "unknown source $name" >&2; exit 1; }
    read -r _ version sha size url <<<"$line"
    file="$SRC/$name-$version.tar.${url##*.tar.}"
    [ -f "$file" ] || curl --proto '=https' --tlsv1.2 -fsSL -o "$file" "$url"
    if [ "$(sha256_of "$file")" != "$sha" ] || [ "$(size_of "$file")" != "$size" ]; then
        echo "SHA-256/size mismatch for $name" >&2
        rm -f "$file"
        exit 1
    fi
    dir="$BUILD/$name"
    rm -rf "$dir" && mkdir -p "$dir"
    tar -xf "$file" -C "$dir" --strip-components=1
    echo "$dir"
}

meson_build() { # <srcdir> <meson args...>
    local dir="$1"
    shift
    meson setup "$dir/_build" "$dir" ${MESON_CROSS[@]+"${MESON_CROSS[@]}"} --prefix="$PREFIX" --libdir=lib --buildtype=release \
        --default-library=static --prefer-static --wrap-mode=nodownload -Db_ndebug=true "$@"
    meson install -C "$dir/_build" --quiet
}

build_dav1d() {
    local dir
    dir="$(fetch dav1d)"
    meson_build "$dir" -Denable_tools=false -Denable_tests=false -Denable_examples=false
}

build_freetype() {
    local dir
    dir="$(fetch freetype)"
    meson_build "$dir" -Dbrotli=disabled -Dbzip2=disabled -Dharfbuzz=disabled -Dpng=disabled \
        -Dzlib=internal -Dtests=disabled
}

build_fribidi() {
    local dir
    dir="$(fetch fribidi)"
    meson_build "$dir" -Ddocs=false -Dbin=false -Dtests=false
}

build_harfbuzz() {
    local dir
    dir="$(fetch harfbuzz)"
    meson_build "$dir" -Dfreetype=enabled -Dglib=disabled -Dgobject=disabled -Dcairo=disabled \
        -Dicu=disabled -Dgraphite2=disabled -Dintrospection=disabled -Ddocs=disabled -Dtests=disabled \
        -Dutilities=disabled -Dchafa=disabled -Dcoretext=disabled -Ddirectwrite=disabled -Dgdi=disabled
}

build_libass() { # <font provider args...>
    local dir
    dir="$(fetch libass)"
    meson_build "$dir" -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled \
        -Dcheckasm=disabled -Dlibunibreak=disabled -Drequire-system-font-provider=false "$@"
}

build_libplacebo() {
    local dir
    dir="$(fetch libplacebo)"
    # The release tarball has empty submodule dirs; fill them from the pinned tarballs.
    for sub in glad jinja markupsafe fast_float vulkan-headers; do
        local subdir
        subdir="$(fetch "$sub")"
        local dest="$sub"
        [ "$sub" = vulkan-headers ] && dest=Vulkan-Headers # only its headers: libplacebo's stubs include them
        rm -rf "${dir:?}/3rdparty/$dest"
        mv "$subdir" "$dir/3rdparty/$dest"
    done
    meson_build "$dir" -Dvulkan=disabled -Dopengl=enabled -Dd3d11=disabled -Dglslang=disabled \
        -Dshaderc=disabled -Dlcms=disabled -Ddovi=disabled -Dlibdovi=disabled -Ddemos=false -Dtests=false \
        -Dbench=false -Dfuzz=false -Dunwind=disabled -Dxxhash=disabled
}

# Minimal ffmpeg: decoders, demuxers and protocols Telvy needs, nothing else. No encoders, muxers, devices,
# no `file`/`http`/`data` protocols (VOD bytes come through mpv's telvy:// stream callbacks; live HLS uses https).
FF_DECODERS="h264,vp9,av1,libdav1d,opus,aac,vorbis,webvtt"
FF_DEMUXERS="mov,matroska,hls,webvtt,mpegts,aac,ogg"
FF_PARSERS="h264,vp9,av1,opus,aac,vorbis"
FF_PROTOCOLS="https,tls,tcp,crypto,hls"
FF_FILTERS="aformat,anull,aresample,format,null,scale,buffer,buffersink,abuffer,abuffersink"

build_ffmpeg() {
    local dir
    dir="$(fetch ffmpeg)"
    for p in "$HERE"/patches/ffmpeg/*.patch; do patch -d "$dir" -p1 --forward --quiet <"$p"; done
    (cd "$dir" && ./configure --prefix="$PREFIX" --enable-static --disable-shared --enable-pic \
        --pkg-config-flags=--static --disable-programs --disable-doc --disable-debug --disable-autodetect \
        --disable-everything --disable-avdevice --enable-network --enable-libdav1d \
        --enable-decoder="$FF_DECODERS" --enable-demuxer="$FF_DEMUXERS" --enable-parser="$FF_PARSERS" \
        --enable-protocol="$FF_PROTOCOLS" --enable-filter="$FF_FILTERS" \
        --enable-swscale --enable-swresample --enable-avfilter \
        "${FF_TARGET_ARGS[@]}" &&
        make -j"$JOBS" >/dev/null && make install >/dev/null)
}

build_mpv() {
    local dir
    dir="$(fetch mpv)"
    for p in "$HERE"/patches/mpv/*.patch; do patch -d "$dir" -p1 --forward --quiet <"$p"; done
    meson_build "$dir" --default-library=shared -Dlibmpv=true -Dcplayer=false -Dtests=false \
        -Dfuzzers=false -Dbuild-date=false -Dlua=disabled -Djavascript=disabled -Dlibarchive=disabled \
        -Dcdda=disabled -Ddvdnav=disabled -Ddvbin=disabled -Ddvda=disabled -Dlibbluray=disabled \
        -Dcplugins=disabled -Dlibcurl=disabled -Dlibavdevice=disabled -Drubberband=disabled -Dvapoursynth=disabled \
        -Duchardet=disabled -Diconv=disabled -Djpeg=disabled -Dlcms2=disabled -Dzimg=disabled -Dzlib=disabled \
        -Dsdl2-audio=disabled -Dsdl2-video=disabled -Dsdl2-gamepad=disabled -Djack=disabled -Dopenal=disabled \
        -Dcaca=disabled -Dsixel=disabled -Dvulkan=disabled -Dshaderc=disabled -Dspirv-cross=disabled \
        -Dsubrandr=disabled -Dmanpage-build=disabled -Dhtml-build=disabled -Dpdf-build=disabled \
        -Dplain-gl=enabled -Dgl=enabled "${MPV_OS_ARGS[@]}"
}

# step <function> [args]: runs a build step once per work dir (rerun after a failure resumes at the failed step).
step() {
    local marker="$WORK/done/$1"
    [ -f "$marker" ] && return 0
    "$@"
    mkdir -p "$WORK/done" && touch "$marker"
}

# Writes licenses + the source list next to the library (GPL corresponding source, spec AC-35).
write_licenses() {
    local lic="$OUT/licenses"
    mkdir -p "$lic"
    cp "$BUILD/mpv/LICENSE.GPL" "$lic/mpv-LICENSE.GPL"
    cp "$BUILD/mpv/Copyright" "$lic/mpv-Copyright"
    cp "$BUILD/ffmpeg/COPYING.LGPLv2.1" "$lic/ffmpeg-COPYING.LGPLv2.1"
    cp "$BUILD/ffmpeg/LICENSE.md" "$lic/ffmpeg-LICENSE.md"
    cp "$BUILD/libplacebo/LICENSE" "$lic/libplacebo-LICENSE"
    cp "$BUILD/dav1d/COPYING" "$lic/dav1d-COPYING"
    cp "$BUILD/libass/COPYING" "$lic/libass-COPYING"
    cp "$BUILD/freetype/LICENSE.TXT" "$lic/freetype-LICENSE.TXT"
    cp "$BUILD/freetype/docs/FTL.TXT" "$lic/freetype-FTL.TXT"
    cp "$BUILD/fribidi/COPYING" "$lic/fribidi-COPYING"
    cp "$BUILD/harfbuzz/COPYING" "$lic/harfbuzz-COPYING"
    [ -d "$BUILD/openssl" ] && cp "$BUILD/openssl/LICENSE.txt" "$lic/openssl-LICENSE.txt"
    cp "$HERE/sources.lock" "$OUT/SOURCES.lock"
}

# Packs $OUT into a deterministic tar.gz and prints its SHA-256 + size for natives.lock.toml.
package() {
    local name="libmpv-$TARGET.tar.gz"
    (cd "$OUT" && find . -type f | LC_ALL=C sort | sed 's#^\./##' >"$WORK/out/$TARGET.files")
    local owner=(--owner=0 --group=0 --numeric-owner)
    tar --version 2>/dev/null | grep -q bsdtar && owner=(--uid 0 --gid 0)
    (cd "$OUT" && COPYFILE_DISABLE=1 tar "${owner[@]}" -cf - -T "$WORK/out/$TARGET.files" | gzip -n -9 >"$WORK/out/$name")
    echo "artifact=$WORK/out/$name sha256=$(sha256_of "$WORK/out/$name") size=$(size_of "$WORK/out/$name")"
}
