#!/usr/bin/env bash
# Regenerates the player-media3 host-test fixtures (player-media3 spec §6.1). Output is CC0: synthetic test
# patterns and sine tones produced by ffmpeg, no third-party content.
#
#   tools/player-fixtures/generate.sh            # writes player/media3/src/androidSharedTest/resources/fixtures/
#
# Streams mirror YouTube's adaptive formats: video-only H.264 (fMP4) and VP9 (WebM) at two heights each, two AAC
# audio tracks (en/de) in fMP4, every file with an index (fMP4 `sidx`, WebM `Cues` before the clusters) so the DASH
# `SegmentBase` path can be used, plus one WebVTT subtitle. Byte ranges of the init and index segments are written
# to fixtures.json. Requires ffmpeg (libx264, libvpx) and python3.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/player/media3/src/androidSharedTest/resources/fixtures"
mkdir -p "$out"
duration=12
fps=25
common=(-hide_banner -loglevel error -y)
out_opts=(-t "$duration" -map_metadata -1 -fflags +bitexact)

video() { # codec height
  local codec=$1 height=$2 width=$(( $2 * 16 / 9 / 2 * 2 ))
  local src=(-f lavfi -i "testsrc2=size=${width}x${height}:rate=${fps}")
  if [[ $codec == h264 ]]; then
    ffmpeg "${common[@]}" "${src[@]}" "${out_opts[@]}" -an -c:v libx264 -profile:v baseline -preset veryfast -b:v 60k -g $fps \
      -keyint_min $fps -sc_threshold 0 -pix_fmt yuv420p -flags +bitexact \
      -movflags +dash+global_sidx -f mp4 "$out/h264_${height}.mp4"
  else
    ffmpeg "${common[@]}" "${src[@]}" "${out_opts[@]}" -an -c:v libvpx-vp9 -b:v 60k -g $fps -keyint_min $fps -deadline realtime \
      -row-mt 1 -pix_fmt yuv420p -dash 1 -cues_to_front 1 -f webm "$out/vp9_${height}.webm"
  fi
}

audio() { # language frequency
  ffmpeg "${common[@]}" -f lavfi -i "sine=frequency=$2:sample_rate=44100" "${out_opts[@]}" -vn -ac 2 -c:a aac -b:a 32k -frag_duration 1000000 \
    -movflags +dash+global_sidx -f mp4 "$out/audio_$1.m4a"
}

video h264 144
video h264 240
video vp9 144
video vp9 240
audio en 440
audio de 660

cat > "$out/subtitles_en.vtt" <<'VTT'
WEBVTT

00:00:01.000 --> 00:00:02.500
First <b>cue</b>

00:00:04.000 --> 00:00:05.500
Second cue
second line
VTT

python3 "$root/tools/player-fixtures/ranges.py" "$out" > "$out/fixtures.json"
