#!/usr/bin/env bash
# setup-chromium.sh — locate or download chrome-headless-shell for Remotion renders.
#
# Usage:
#   bash scripts/setup-chromium.sh --check   # read-only: print existing binary path (exit 1 if none)
#   bash scripts/setup-chromium.sh --url     # print the Chrome-for-Testing download URL only
#   bash scripts/setup-chromium.sh           # download + extract if missing (ASK THE USER FIRST!)
#
# Env overrides:
#   CHROMIUM_DIR=$WORK_DIR/chromium       install directory
#   CFT_JSON_URL=<url|file://...>             Chrome for Testing JSON endpoint
#   REMOTION_BROWSER=/path/to/binary          use this binary if executable
#   CHROME_VERSION=158.0.8127.2               skip the JSON lookup and download this exact version
#                                             (use when googlechromelabs.github.io is blocked)
#
# Downloads ~190 MB zip / ~380 MB extracted. Never run without explicit user permission.
set -euo pipefail

# Folder kerja di luar proyek (binary Chromium, log, PID). Bisa diganti lewat env WORK_DIR.
WORK_DIR="${WORK_DIR:-${TMPDIR:-/tmp}/remotion-video}"
mkdir -p "$WORK_DIR"

SETUP_DIR="${CHROMIUM_DIR:-$WORK_DIR/chromium}"
CFT_JSON_URL="${CFT_JSON_URL:-https://googlechromelabs.github.io/chrome-for-testing/last-known-good-versions-with-downloads.json}"
MODE="install"
FORCE=0

for arg in "$@"; do
  case "$arg" in
    --check) MODE="check" ;;
    --url) MODE="url" ;;
    --force) FORCE=1 ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

find_existing() {
  local c
  # shellcheck disable=SC2086
  for c in \
    "${REMOTION_BROWSER:-}" \
    "$SETUP_DIR"/chrome-headless-shell-*/chrome-headless-shell \
    "$SETUP_DIR"/chrome-*/chrome \
    $WORK_DIR/chrome153/chrome-headless-shell-*/chrome-headless-shell \
    $WORK_DIR/chrome-linux-arm64/chrome \
    "${TMPDIR:-/tmp}"/cinematic-video/chromium/chrome-headless-shell-*/chrome-headless-shell \
    "${TMPDIR:-/tmp}"/cinematic-video/chrome153/chrome-headless-shell-*/chrome-headless-shell \
    "$HOME"/.cache/remotion/*/chrome-headless-shell-*/chrome-headless-shell \
    "$HOME"/.cache/remotion/chrome-headless-shell-*/chrome-headless-shell; do
    if [ -n "$c" ] && [ -x "$c" ]; then
      echo "$c"
      return 0
    fi
  done
  return 1
}

if existing="$(find_existing)"; then
  echo "found: $existing"
  exit 0
fi

if [ "$MODE" = "check" ]; then
  echo "missing: no chrome-headless-shell found (would install into $SETUP_DIR)" >&2
  exit 1
fi

detect_platform() {
  local os arch
  os="$(uname -s)"
  arch="$(uname -m)"
  case "$os/$arch" in
    Linux/x86_64|Linux/amd64) echo "linux64" ;;
    Linux/aarch64|Linux/arm64) echo "linux-arm64" ;;
    Darwin/x86_64) echo "mac-x64" ;;
    Darwin/arm64) echo "mac-arm64" ;;
    MINGW*|MSYS*|CYGWIN*) echo "win64" ;;
    *) echo "unsupported platform: $os/$arch" >&2; return 1 ;;
  esac
}

PLATFORM="$(detect_platform)"
mkdir -p "$SETUP_DIR"
TMP_JSON="$SETUP_DIR/.cft.json"

fetch_versions() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "$CFT_JSON_URL" -o "$TMP_JSON"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "$TMP_JSON" "$CFT_JSON_URL"
  else
    echo "butuh curl atau wget untuk mengunduh daftar versi Chrome for Testing" >&2
    exit 1
  fi
}

resolve_url() {
  local product="$1"   # chrome-headless-shell | chrome
  node -e '
    const fs = require("fs");
    const data = JSON.parse(fs.readFileSync(process.argv[1], "utf8"));
    const [platform, product] = process.argv.slice(2);
    // Chrome for Testing has had two JSON shapes:
    //   new (2026+): {channels: {Stable: {downloads: {...}}}}
    //   old:         {versions: [{downloads: {...}}]}
    //   known-good-versions-with-downloads: {versions: [...oldest..newest]}
    const cand = data.channels && data.channels.Stable ? data.channels.Stable.downloads : null;
    const downloads =
      cand ||
      (data.versions && data.versions.length
        ? (data.versions[data.versions.length - 1].downloads || data.versions[0].downloads)
        : data.downloads);
    if (!downloads) {
      console.error("unexpected Chrome for Testing JSON (no downloads found)");
      process.exit(1);
    }
    const order = product === "chrome-headless-shell"
      ? ["chrome-headless-shell", "chrome"]
      : ["chrome", "chrome-headless-shell"];
    for (const key of order) {
      const hit = (downloads[key] || []).find((x) => x.platform === platform);
      if (hit) { console.log(hit.url); process.exit(0); }
    }
    console.error("no download for " + platform + " in " + JSON.stringify(Object.keys(downloads)));
    process.exit(1);
  ' "$TMP_JSON" "$PLATFORM" "$product"
}

direct_url() {
  echo "https://storage.googleapis.com/chrome-for-testing-public/$CHROME_VERSION/$PLATFORM/chrome-headless-shell-$PLATFORM.zip"
}

if [ "$MODE" = "url" ]; then
  if [ -n "${CHROME_VERSION:-}" ]; then echo "platform=$PLATFORM"; direct_url; exit 0; fi
  fetch_versions
  echo "platform=$PLATFORM"
  resolve_url chrome-headless-shell
  exit 0
fi

echo "[setup-chromium] platform=$PLATFORM dir=$SETUP_DIR"
if [ -n "${CHROME_VERSION:-}" ]; then
  URL="$(direct_url)"
else
  fetch_versions
  URL="$(resolve_url chrome-headless-shell)"
fi
ZIP="$SETUP_DIR/chrome-for-testing.zip"
echo "[setup-chromium] downloading $URL"
if command -v curl >/dev/null 2>&1; then
  curl -fL --retry 2 -o "$ZIP" "$URL"
else
  wget -O "$ZIP" "$URL"
fi

if ! command -v unzip >/dev/null 2>&1; then
  echo "butuh 'unzip' untuk mengekstrak $ZIP" >&2
  exit 1
fi
unzip -q -o "$ZIP" -d "$SETUP_DIR"
rm -f "$ZIP" "$TMP_JSON"

BIN="$(find "$SETUP_DIR" -type f -name chrome-headless-shell -perm -u+x 2>/dev/null | head -1 || true)"
if [ -z "$BIN" ]; then
  BIN="$(find "$SETUP_DIR" -type f -name chrome-headless-shell 2>/dev/null | head -1 || true)"
  [ -n "$BIN" ] && chmod +x "$BIN"
fi
if [ -z "$BIN" ]; then
  echo "binary chrome-headless-shell tidak ditemukan setelah ekstrak" >&2
  exit 1
fi

echo "[setup-chromium] installed: $BIN"
"$BIN" --version 2>&1 | head -1 || true
echo
echo "Pakai di Remotion:"
echo "  --browser-executable=\"$BIN\" --gl=egl \\"
echo "    --chromium-flags='{\"enable-unsafe-swiftshader\":true,\"disable-gpu-sandbox\":true}'"
