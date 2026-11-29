#!/usr/bin/env bash
# Generates the player-mpv test fixtures (spec player-mpv §7 decision 8) with a developer ffmpeg that has encoders
# (libx264, libvpx-vp9, libsvtav1, libopus; e.g. `brew install ffmpeg`). Telvy's bundled minimal ffmpeg has no
# encoders. Content is synthetic (lavfi testsrc2/sine/color) and therefore CC0.
#
#   player/mpv/fixtures/generate.sh test       -> src/desktopTest/resources/fixtures (committed, < 2 MB, SHA256SUMS)
#   player/mpv/fixtures/generate.sh probe      -> src/desktopMain/resources/.../probe (committed; 1 s 1080p, §3.4)
#   player/mpv/fixtures/generate.sh prototype  -> build/prototype-media (NOT committed; 1080p/4K for AC-1…AC-6)
#
# Encoders are not bit-reproducible across ffmpeg versions, so the committed files are the reference and
# SHA256SUMS pins them; regenerate only when the fixture set changes, in a reviewed PR.
set -euo pipefail
cd "$(dirname "$0")/.."
FF=(ffmpeg -hide_banner -loglevel error -y -bitexact)

video() { # <out> <codec args...>; input from $SRC
    "${FF[@]}" -f lavfi -i "$SRC" -an "${@:2}" "$1"
}

opus() { # <out> <frequency> <language> <seconds>
    "${FF[@]}" -f lavfi -i "sine=frequency=$2:sample_rate=48000:duration=$4" -ac 2 -c:a libopus -b:a 48k \
        -metadata:s:a:0 language="$3" -f webm "$1"
}

case "${1:-test}" in
test)
    OUT=src/desktopTest/resources/fixtures
    mkdir -p "$OUT"
    for size in 160x90 320x180; do
        SRC="testsrc2=size=$size:rate=30:duration=12"
        video "$OUT/h264-${size#*x}p.mp4" -c:v libx264 -preset veryslow -profile:v main -pix_fmt yuv420p -g 30 \
            -b:v 60k -movflags +faststart
        video "$OUT/vp9-${size#*x}p.webm" -c:v libvpx-vp9 -deadline good -cpu-used 4 -b:v 60k -g 30 -f webm
    done
    SRC="testsrc2=size=320x180:rate=30:duration=12"
    video "$OUT/av1-180p.webm" -c:v libsvtav1 -svtav1-params log-level=0 -preset 8 -b:v 60k -g 30 -f webm
    # Solid colour (#3366CC) 16:9 clip for the render-path pixel checks (AC-27).
    SRC="color=c=0x3366CC:size=320x180:rate=30:duration=12"
    video "$OUT/solid-180p.webm" -c:v libvpx-vp9 -deadline good -b:v 20k -g 30 -f webm
    opus "$OUT/audio-en.webm" 440 eng 12
    opus "$OUT/audio-de.webm" 660 deu 12
    cat >"$OUT/subtitles-en.vtt" <<'VTT'
WEBVTT

00:00:01.000 --> 00:00:03.000
Hello from Telvy

00:00:05.000 --> 00:00:07.000
Second cue
VTT
    (cd "$OUT" && shasum -a 256 $(ls | grep -v SHA256SUMS | sort) >SHA256SUMS)
    du -ch "$OUT"/* | tail -1
    ;;
probe)
    # Decoder-capability probe clips (spec §3.4): 1 s of 1080p per codec, shipped in the module's resources.
    OUT=src/desktopMain/resources/tv/telvy/player/mpv/probe
    mkdir -p "$OUT"
    SRC="testsrc2=size=1920x1080:rate=30:duration=1"
    video "$OUT/h264-1080p.mkv" -c:v libx264 -preset veryslow -pix_fmt yuv420p -b:v 150k -g 30 -f matroska
    video "$OUT/vp9-1080p.mkv" -c:v libvpx-vp9 -deadline good -b:v 150k -g 30 -f matroska
    video "$OUT/av1-1080p.mkv" -c:v libsvtav1 -preset 8 -b:v 150k -g 30 -f matroska
    (cd "$OUT" && shasum -a 256 *.mkv >SHA256SUMS)
    ls -la "$OUT"
    ;;
prototype)
    OUT=build/prototype-media
    mkdir -p "$OUT"
    SRC="testsrc2=size=1920x1080:rate=60:duration=75"
    video "$OUT/vp9-1080p60.webm" -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 6M -g 120 -f webm
    SRC="testsrc2=size=1920x1080:rate=30:duration=75"
    video "$OUT/av1-1080p30.webm" -c:v libsvtav1 -preset 10 -b:v 4M -g 120 -f webm
    video "$OUT/h264-1080p30.mp4" -c:v libx264 -preset veryfast -b:v 6M -g 60 -pix_fmt yuv420p
    SRC="testsrc2=size=3840x2160:rate=60:duration=75"
    video "$OUT/vp9-2160p60.webm" -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 20M -g 120 -f webm
    opus "$OUT/audio.webm" 440 eng 75
    ls -la "$OUT"
    ;;
*) echo "usage: $0 test|prototype" >&2 && exit 1 ;;
esac
