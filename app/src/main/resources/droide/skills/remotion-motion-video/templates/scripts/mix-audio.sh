#!/usr/bin/env bash
# mix-audio.sh — music + voice-over → one ducked, loudness-normalised WAV for Remotion.
#
#   bash scripts/mix-audio.sh public/audio/music.wav public/audio/vo.wav public/audio/mix.wav [music_db=-8] [lufs=-14]
#
# - VO is cleaned (high-pass 80 Hz, gentle compression), music sits `music_db` lower and
#   ducks a further ~8 dB while the VO speaks (sidechain).
# - Two-pass loudnorm to the target (default -14 LUFS, true peak -1.5 dBTP) for TikTok/Reels.
# Pass "-" as music for VO only, or "-" as VO to just normalise the music.
set -euo pipefail
MUSIC="${1:?music.wav or -}"
VO="${2:?vo.wav}"
OUT="${3:?out.wav}"
MDB="${4:--8}"
LUFS="${5:--14}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

if [ "$VO" = "-" ]; then
  ffmpeg -v error -y -i "$MUSIC" -ar 48000 -ac 2 "$TMP/pre.wav"
elif [ "$MUSIC" = "-" ]; then
  ffmpeg -v error -y -i "$VO" -af "highpass=f=80,acompressor=threshold=-20dB:ratio=3:attack=5:release=120" -ar 48000 -ac 2 "$TMP/pre.wav"
else
  ffmpeg -v error -y -i "$MUSIC" -i "$VO" -filter_complex "\
[1:a]highpass=f=80,acompressor=threshold=-20dB:ratio=3:attack=5:release=120,aresample=48000,aformat=channel_layouts=stereo,asplit=2[vo][sc];\
[0:a]aresample=48000,aformat=channel_layouts=stereo,volume=${MDB}dB[m];\
[m][sc]sidechaincompress=threshold=0.03:ratio=6:attack=15:release=350[duck];\
[duck][vo]amix=inputs=2:duration=longest:normalize=0[mix]" -map "[mix]" "$TMP/pre.wav"
fi

# pass 1: measure
J="$(ffmpeg -hide_banner -nostats -i "$TMP/pre.wav" -af "loudnorm=I=${LUFS}:TP=-1.5:LRA=11:print_format=json" -f null - 2>&1 | sed -n '/^{/,/^}/p')"
val() { echo "$J" | sed -n "s/.*\"$1\" : \"\(.*\)\".*/\1/p"; }
# pass 2: apply
ffmpeg -v error -y -i "$TMP/pre.wav" -af "loudnorm=I=${LUFS}:TP=-1.5:LRA=11:measured_I=$(val input_i):measured_TP=$(val input_tp):measured_LRA=$(val input_lra):measured_thresh=$(val input_thresh):offset=$(val target_offset):linear=true" -ar 48000 "$OUT"
ffmpeg -hide_banner -nostats -i "$OUT" -filter_complex ebur128=peak=true -f null - 2>&1 | grep -E "^\s+(I|Peak):" | tail -2
echo "→ $OUT"
