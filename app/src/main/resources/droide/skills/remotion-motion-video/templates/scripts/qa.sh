#!/usr/bin/env bash
# qa.sh — check a rendered video before you deliver it.
#
#   bash scripts/qa.sh out/video.mp4 [frames…]
#   bash scripts/qa.sh out/lyric.mp4 0 45 120 299      # also extract these frame numbers
#
# Prints: stream info, loudness (integrated LUFS, true peak), black/frozen segments,
# and writes out/qa/<name>-sheet.jpg (4x4 contact sheet) + out/qa/<name>-f<N>.jpg.
set -euo pipefail
IN="${1:?usage: qa.sh <video> [frames…]}"
shift || true
NAME="$(basename "${IN%.*}")"
QA="$(dirname "$IN")/qa"
mkdir -p "$QA"

echo "== streams"
ffprobe -v error -show_entries format=duration,size,bit_rate \
  -show_entries stream=codec_name,profile,width,height,r_frame_rate,pix_fmt,sample_rate,channels,nb_frames \
  -of default=nw=1 "$IN"

echo "== loudness (target social: -14 LUFS ±1, true peak ≤ -1.0 dBTP)"
ffmpeg -hide_banner -nostats -i "$IN" -filter_complex ebur128=peak=true -f null - 2>&1 | grep -E "^\s+(I|LRA|Peak):" | tail -3 || echo "(no audio stream)"

echo "== black frames (≥0.1 s) / frozen picture (≥1.5 s)"
ffmpeg -hide_banner -nostats -i "$IN" -vf "blackdetect=d=0.1:pix_th=0.06,freezedetect=n=0.002:d=1.5" -an -f null - 2>&1 \
  | grep -E "black_start|freeze_start|freeze_duration" | sed 's/^.*\] //' || true

DUR="$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$IN")"
echo "== contact sheet → $QA/$NAME-sheet.jpg"
ffmpeg -v error -y -i "$IN" -vf "fps=16/${DUR},scale=270:-1,tile=4x4:padding=6:color=0x202020" -frames:v 1 "$QA/$NAME-sheet.jpg"

for f in "$@"; do
  ffmpeg -v error -y -i "$IN" -vf "select=eq(n\,$f),scale=540:-1" -frames:v 1 "$QA/$NAME-f$f.jpg"
  echo "frame $f → $QA/$NAME-f$f.jpg"
done
