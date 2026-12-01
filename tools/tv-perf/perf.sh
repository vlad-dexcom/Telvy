#!/usr/bin/env bash
# tv-performance §3.3: scripted D-pad scenarios on a TV over adb, measured with `dumpsys gfxinfo`.
#
# Usage: ANDROID_SERIAL=<serial> tools/tv-perf/perf.sh <out-dir> <scenario>... [-r <runs>]
# Scenarios: cold focus focusfast rows rowsfast drawer drawerback player search
#
# Safety: the device must be given explicitly (ANDROID_SERIAL); the script only force-stops and starts the app (it
# never clears data), and it aborts before pressing a key while Telvy is not in the foreground, so keys never reach
# the launcher or system settings. Results: <out-dir>/<scenario>.<run>.txt (gfxinfo framestats), cold.txt.
set -euo pipefail

: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to the adb serial of the TV; a default device is never used}"
PKG=${TELVY_PACKAGE:-tv.telvy.foss}
OUT=$1
shift
RUNS=3
SCENARIOS=()
while [ $# -gt 0 ]; do
  case $1 in
    -r) RUNS=$2; shift 2 ;;
    *) SCENARIOS+=("$1"); shift ;;
  esac
done
mkdir -p "$OUT"

a() { adb -s "$ANDROID_SERIAL" shell "$@"; }
foreground() { a dumpsys activity activities | grep topResumedActivity | grep -q " $PKG/"; }
guard() {
  if ! foreground; then
    echo "ABORT: $PKG is not in the foreground; not pressing more keys" >&2
    a dumpsys activity activities | grep topResumedActivity >&2 || true
    exit 2
  fi
}
# D-pad moves cannot leave the app, so a batch is guarded once; keys that can leave a screen are guarded each time.
keys() {
  local n=$1 key=$2 gap=${3:-0.3}
  guard
  for _ in $(seq "$n"); do
    case $key in BACK | DPAD_CENTER | ENTER) guard ;; esac
    a input keyevent "$key"
    sleep "$gap"
  done
}
reset() { a dumpsys gfxinfo "$PKG" reset > /dev/null; }
dump() {
  guard
  a dumpsys gfxinfo "$PKG" framestats > "$OUT/$1.$2.txt"
}
fresh() {
  a am force-stop "$PKG"
  sleep 1
  a am start -W -n "$PKG/tv.telvy.MainActivity" > /dev/null
  sleep 8
  guard
}
ime_shown() { a dumpsys input_method | grep -q "mInputShown=true"; }
home() { a input keyevent HOME; sleep 1; }

scenario() {
  local s=$1 r=$2
  case $s in
    focus) fresh; keys 1 DPAD_DOWN; sleep 1; reset; keys 12 DPAD_RIGHT 0.35; keys 12 DPAD_LEFT 0.35; dump "$s" "$r" ;;
    focusfast) fresh; keys 1 DPAD_DOWN; sleep 1; reset; keys 15 DPAD_RIGHT 0.12; keys 15 DPAD_LEFT 0.12; dump "$s" "$r" ;;
    rows) fresh; reset; keys 8 DPAD_DOWN 0.45; keys 8 DPAD_UP 0.45; dump "$s" "$r" ;;
    rowsfast) fresh; reset; keys 10 DPAD_DOWN 0.15; keys 10 DPAD_UP 0.15; dump "$s" "$r" ;;
    drawer)
      fresh; keys 1 DPAD_DOWN; sleep 1; reset
      for _ in 1 2 3; do
        keys 1 DPAD_LEFT 0.8; keys 2 DPAD_DOWN 0.4; keys 2 DPAD_UP 0.4; keys 1 DPAD_RIGHT 0.8
      done
      dump "$s" "$r" ;;
    drawerback)
      # navigation-restyle §3.8: as `drawer`, but Back closes the drawer (on Home: the first Back never exits).
      fresh; keys 1 DPAD_DOWN; sleep 1; reset
      for _ in 1 2 3; do
        keys 1 DPAD_LEFT 0.8; keys 2 DPAD_DOWN 0.4; keys 2 DPAD_UP 0.4; keys 1 BACK 0.8
      done
      dump "$s" "$r" ;;
    player)
      # DOWN shows a hidden overlay and only moves focus in a shown one, so each BACK below hides a shown overlay.
      fresh; keys 1 DPAD_DOWN; sleep 1; keys 1 DPAD_CENTER; sleep 9; keys 1 DPAD_DOWN; sleep 1; reset
      for _ in 1 2 3 4; do keys 1 BACK 1.5; keys 1 DPAD_DOWN 1.5; done
      keys 3 DPAD_RIGHT 0.4; keys 1 BACK 1.5; keys 3 DPAD_RIGHT 0.6; sleep 1.5
      dump "$s" "$r"; home ;;
    search)
      fresh; keys 1 DPAD_LEFT 1.5; keys 1 DPAD_DOWN 1.5; keys 1 DPAD_CENTER 2.5; reset
      guard; a input text blender; sleep 2; keys 1 ENTER 4
      if ime_shown; then keys 1 BACK 1; fi
      keys 1 DPAD_DOWN 0.5; keys 6 DPAD_RIGHT 0.35; keys 4 DPAD_DOWN 0.45
      dump "$s" "$r"; home ;;
    *) echo "unknown scenario: $s" >&2; exit 1 ;;
  esac
}

for s in "${SCENARIOS[@]}"; do
  if [ "$s" = cold ]; then
    for _ in 1 2 3 4 5; do
      a am force-stop "$PKG"; sleep 2
      a am start -W -n "$PKG/tv.telvy.MainActivity" | grep TotalTime
      sleep 6
    done | tee "$OUT/cold.txt"
    home
    continue
  fi
  for r in $(seq "$RUNS"); do scenario "$s" "$r"; done
done
