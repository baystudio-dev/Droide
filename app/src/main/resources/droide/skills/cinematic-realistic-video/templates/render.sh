#!/usr/bin/env bash
# render.sh — render a Remotion composition with the proven Chromium + flags setup.
#
# Usage (from project root):
#   COMP=RossoCorsa bash scripts/render.sh out/rosso-corsa.mp4
#   COMP=RossoCorsa STILL_FRAME=150 bash scripts/render.sh out/poster.png
#   COMP=RossoCorsa bash scripts/render.sh --partial 0-89 out/clip.mp4
#   BROWSER_MODE=full-xvfb REMOTION_BROWSER=$WORK_DIR/chrome-linux-arm64/chrome \
#     COMP=RossoCorsa bash scripts/render.sh out/video.mp4
#
# Env: REMOTION_BROWSER (binary), BROWSER_MODE=auto|full-xvfb, CONCURRENCY (default 4),
#      CRF (default 16), STILL_FRAME, PARTIAL_FRAMES (e.g. 0-89), COMP.
# Never installs or downloads anything. If no Chromium is found it prints instructions and exits.
set -euo pipefail

# Folder kerja di luar proyek (binary Chromium, log, PID). Bisa diganti lewat env WORK_DIR.
WORK_DIR="${WORK_DIR:-${TMPDIR:-/tmp}/cinematic-video}"
mkdir -p "$WORK_DIR"

COMP="${COMP:-CinematicFilm}"
STILL_FRAME="${STILL_FRAME:-}"
PARTIAL_FRAMES="${PARTIAL_FRAMES:-}"
MODE="${BROWSER_MODE:-auto}"
CONCURRENCY="${CONCURRENCY:-4}"
CRF="${CRF:-16}"
OUT="${OUT:-out/video.mp4}"

if [ "${1:-}" = "--partial" ]; then
  PARTIAL_FRAMES="${2:-}"
  shift 2 || true
fi
if [ "$#" -ge 1 ]; then
  OUT="$1"
fi

find_headless() {
  local c
  for c in \
    "${REMOTION_BROWSER:-}" \
    $WORK_DIR/chrome153/chrome-headless-shell-*/chrome-headless-shell \
    $WORK_DIR/chromium/chrome-headless-shell-*/chrome-headless-shell \
    "$HOME"/.cache/remotion/*/chrome-headless-shell-*/chrome-headless-shell; do
    if [ -n "$c" ] && [ -x "$c" ]; then
      echo "$c"
      return 0
    fi
  done
  return 1
}

if [ "$MODE" = "full-xvfb" ]; then
  BROWSER="${REMOTION_BROWSER:-$WORK_DIR/chrome-linux-arm64/chrome}"
else
  BROWSER="${REMOTION_BROWSER:-$(find_headless || true)}"
fi

if [ -z "${BROWSER:-}" ] || [ ! -x "$BROWSER" ]; then
  cat >&2 <<'EOF'
Chromium untuk Remotion belum ditemukan.
  1. Minta izin user, lalu jalankan: bash scripts/setup-chromium.sh
  2. Atau set REMOTION_BROWSER=/path/ke/chrome-headless-shell (atau chrome penuh + BROWSER_MODE=full-xvfb)
EOF
  exit 1
fi

FLAGS=(
  --browser-executable="$BROWSER"
  --gl=egl
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'
)

# Android blocks os.networkInterfaces(); patch lets Remotion open its local server.
if [ -f scripts/os-patch.cjs ]; then
  export NODE_OPTIONS="${NODE_OPTIONS:-} --require=./scripts/os-patch.cjs"
fi

XVFB_PID=""
cleanup() {
  if [ -n "$XVFB_PID" ]; then kill "$XVFB_PID" 2>/dev/null || true; fi
}
trap cleanup EXIT

case "$(basename "$BROWSER")" in
  chrome-headless-shell) ;;
  *)
    # Full Chrome/Chromium: needs a display (Xvfb) and --disable-headless.
    export DISPLAY="${DISPLAY:-:99}"
    if ! pgrep -x Xvfb >/dev/null 2>&1; then
      if ! command -v Xvfb >/dev/null 2>&1; then
        echo "Chrome penuh butuh Xvfb. Minta izin user untuk instal xvfb, atau pakai chrome-headless-shell." >&2
        exit 1
      fi
      Xvfb "$DISPLAY" -screen 0 1920x1080x24 -ac >$WORK_DIR/xvfb.log 2>&1 &
      XVFB_PID=$!
      sleep 1
    fi
    FLAGS+=(--disable-headless)
    CONCURRENCY="${CONCURRENCY_FULL:-2}"
    ;;
esac

if [ -n "$STILL_FRAME" ]; then
  npx remotion still "$COMP" "$OUT" --frame="$STILL_FRAME" "${FLAGS[@]}"
  exit 0
fi

RENDER_ARGS=(render "$COMP" "$OUT" "${FLAGS[@]}"
  --concurrency="$CONCURRENCY" --crf="$CRF" --codec=h264
  --audio-codec=aac --audio-bitrate=320k)
if [ -n "$PARTIAL_FRAMES" ]; then
  RENDER_ARGS+=(--frames="$PARTIAL_FRAMES")
fi

npx remotion "${RENDER_ARGS[@]}"
