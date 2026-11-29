# libmpv natives recipe

Builds the libmpv shared library Telvy's Desktop player (`:player:mpv`) loads, for `windows-x64`, `macos-arm64`,
`macos-x64` and `linux-x64` (spec [`player-mpv`](../../docs/specs/player-mpv.md) §3.6, plan §3.10). The result of
each build is a single shared library with every third-party dependency linked statically, plus license texts and the
source list; its SHA-256 and size are pinned in [`player/mpv/natives.lock.toml`](../../player/mpv/natives.lock.toml).
The app never downloads natives at runtime; Gradle downloads the pinned archive at build time, verifies it before
extraction, and the runtime re-verifies every file before loading.

## Sources

[`sources.lock`](sources.lock) pins every source tarball (name, version, SHA-256, size, URL). `common.sh` verifies
each tarball before it is extracted and fails on any mismatch. Patches applied on top:

| Patch | Why |
|---|---|
| `patches/ffmpeg/0001-securetransport-min-tls12.patch` | macOS live HLS: never negotiate below TLS 1.2 |
| `patches/ffmpeg/0002-schannel-min-tls12.patch` | Windows live HLS: TLS 1.2/1.3 only, regardless of system policy |
| `patches/mpv/0001-view-swift-without-vulkan.patch` | mpv 0.42 macOS build without Vulkan (upstream references a Vulkan-only class) |

## Feature set (minimal attack surface)

- **ffmpeg**: `--disable-everything`, then only decoders `h264, vp9, av1 (hwaccel), libdav1d, opus, aac, vorbis,
  webvtt`; demuxers `mov, matroska, hls, webvtt, mpegts, aac, ogg`; protocols `https, tls, tcp, crypto, hls` (no
  `file`, `http`, `data`); the parsers/bitstream filters those select; platform hwaccels (VideoToolbox, D3D11VA/DXVA2,
  VA-API). No encoders, muxers, devices or programs. The DASH demuxer is not built (it needs libxml2); YouTube live
  is played from its HLS manifest (spec §3.3).
- **mpv**: `libmpv` only, `-Dlua=disabled -Djavascript=disabled -Dcplugins=disabled -Dlibarchive=disabled
  -Dcdda=disabled -Ddvdnav=disabled -Dlibbluray=disabled -Dlibcurl=disabled`, no X11/Wayland/SDL/Vulkan.
- **libplacebo** (OpenGL only), **dav1d**, **libass** + FreeType/HarfBuzz/FriBidi (mpv requires libass even though
  Telvy never lets mpv draw subtitles).

## TLS backend per OS (live HLS only)

VOD media never goes through ffmpeg's network stack: Kotlin fetches it with the `core:network` client and feeds mpv
through the `telvy://` stream callbacks. Only live HLS is fetched by ffmpeg, with `tls-verify=yes` and the protocol
whitelist `https,tls,tcp,crypto,hls`:

| OS | ffmpeg TLS backend | Trust store | Minimum version |
|---|---|---|---|
| Windows | Schannel | Windows certificate store | TLS 1.2 (patch 0002) |
| macOS | Secure Transport | macOS keychain / system trust | TLS 1.2 (patch 0001) |
| Linux | OpenSSL 3.5 LTS, linked statically | distro CA bundle, passed as `tls-ca-file` (first of `/etc/ssl/certs/ca-certificates.crt`, `/etc/pki/tls/certs/ca-bundle.crt`, `/etc/ssl/ca-bundle.pem`, `/etc/ssl/cert.pem`) | TLS 1.2 (built with `no-ssl3 no-tls1 no-tls1_1`) |

## Building

| Platform | Host | Command |
|---|---|---|
| macOS arm64 / x64 | macOS with Xcode CLT, `brew install meson ninja nasm pkgconf` | `tools/libmpv/build-macos.sh arm64` / `x86_64` |
| Linux x64 | Docker (amd64 or arm64 + amd64 emulation) | see header of `build-linux.sh` |
| Windows x64 | Docker (any arch) | see header of `build-windows.sh` |

Every script ends with a dependency check (only OS libraries may remain: macOS frameworks + `/usr/lib`, Linux
`libc/libm/libasound/libpulse/libva/libdrm`, Windows system DLLs; Linux additionally checks the glibc ≤ 2.31
baseline) and prints `artifact=… sha256=… size=…`. A rerun resumes after the last successful step (`$WORK/done`).

## Publishing / updating

1. Bump `sources.lock` (and patches) in a PR; rebuild all four platforms.
2. Create release `natives-libmpv-<mpv>-<rev>` on `vlad-dexcom/Telvy` with the four `libmpv-<platform>.tar.gz`
   archives and `libmpv-sources-<mpv>-<rev>.tar` (every tarball from `sources.lock` + `tools/libmpv`, the GPL
   corresponding source).
3. Update `player/mpv/natives.lock.toml` (url, sha256, size, versions) and, if options changed, `MpvOptions`
   (`PINNED_MPV`); `./gradlew prePr` (AC-11/AC-12 re-check the loaded version and the option set).

CVE tracking: the versions in `sources.lock` are reviewed on each OSV/Dependabot alert for ffmpeg, mpv, dav1d,
libplacebo, libass, FreeType, HarfBuzz, FriBidi and OpenSSL.
