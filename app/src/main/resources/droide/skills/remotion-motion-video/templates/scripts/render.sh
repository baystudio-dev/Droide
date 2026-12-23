#!/usr/bin/env bash
# render.sh — render a composition with a local Chromium (never downloads anything).
#
#   COMP=LyricVideo bash scripts/render.sh out/lyric.mp4
#   COMP=LyricVideo FRAMES=0-89 bash scripts/render.sh out/test.mp4         # quick partial
#   COMP=LyricVideo STILL_FRAME=120 bash scripts/render.sh out/still.png    # one frame
#   COMP=PromoAd PROPS=src/data/promo.props.json bash scripts/render.sh out/promo.mp4
#
# Env: REMOTION_BROWSER (binary), CONCURRENCY (default 4), CRF (default 18), PROPS (json file),
#      FRAMES (a-b), STILL_FRAME, SCALE (e.g. 0.5 for a fast preview), WORK_DIR.
# Social uploads re-encode anyway: CRF 18 + maxrate 12M is a good master for TikTok/Reels.
set -euo pipefail

WORK_DIR="${WORK_DIR:-${TMPDIR:-/tmp}/remotion-video}"
mkdir -p "$WORK_DIR"
COMP="${COMP:-MotionGraphic}"
OUT="${1:-out/${COMP}.mp4}"
CONCURRENCY="${CONCURRENCY:-4}"
CRF="${CRF:-18}"

find_browser() {
  local c
  for c in \
    "${REMOTION_BROWSER:-}" \
    "$WORK_DIR"/chromium/chrome-headless-shell-*/chrome-headless-shell \
    "${TMPDIR:-/tmp}"/cinematic-video/chromium/chrome-headless-shell-*/chrome-headless-shell \
    "${TMPDIR:-/tmp}"/cinematic-video/chrome153/chrome-headless-shell-*/chrome-headless-shell \
    "$HOME"/.cache/remotion/*/chrome-headless-shell-*/chrome-headless-shell \
    "$HOME"/.cache/remotion/chrome-headless-shell-*/chrome-headless-shell; do
    if [ -n "$c" ] && [ -x "$c" ]; then echo "$c"; return 0; fi
  done
  return 1
}

BROWSER="$(find_browser || true)"
if [ -z "$BROWSER" ]; then
  cat >&2 <<'MSG'
Chromium untuk Remotion belum ada.
  1. Minta izin user (±130–190 MB), lalu: bash scripts/setup-chromium.sh
  2. Atau set REMOTION_BROWSER=/path/ke/chrome-headless-shell
MSG
  exit 1
fi

FLAGS=(
  --browser-executable="$BROWSER"
  --gl=egl
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'
)
[ -n "${PROPS:-}" ] && FLAGS+=(--props="$PROPS")
[ -n "${SCALE:-}" ] && FLAGS+=(--scale="$SCALE")

# Android (Droide) blocks os.networkInterfaces(); the patch lets Remotion open its local server.
if [ -f scripts/os-patch.cjs ]; then
  export NODE_OPTIONS="${NODE_OPTIONS:-} --require=./scripts/os-patch.cjs"
fi
mkdir -p "$(dirname "$OUT")"

if [ -n "${STILL_FRAME:-}" ]; then
  exec npx --no-install remotion still src/index.ts "$COMP" "$OUT" --frame="$STILL_FRAME" "${FLAGS[@]}"
fi

ARGS=(render src/index.ts "$COMP" "$OUT" "${FLAGS[@]}" --concurrency="$CONCURRENCY" --crf="$CRF"
  --codec=h264 --pixel-format=yuv420p --audio-codec=aac --audio-bitrate=320k
  --x264-preset=slow)
[ -n "${FRAMES:-}" ] && ARGS+=(--frames="$FRAMES")
exec npx --no-install remotion "${ARGS[@]}"
