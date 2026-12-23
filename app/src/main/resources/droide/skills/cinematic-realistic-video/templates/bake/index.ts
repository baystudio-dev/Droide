// Bake page: renders every film frame with Three.js/WebGL and POSTs JPEGs to
// scripts/bake-server.mjs. Open through Droide's on-device browser (real GPU WebGL).
//
// URL params:  ?scale=0.5 (preview) | 1 (final)  &q=0.94  &frames=all | 0,64,150
//              &from=121&resume=1 (continue after pause without deleting old frames)
//
// Bundle:
//   npx esbuild bake/index.ts --bundle --format=iife --minify \
//     --define:import.meta.url='"http://127.0.0.1:8130/bake.js"' \
//     --outfile=bake/dist/bake.js
import * as THREE from 'three';
import {createDirector, TOTAL_FRAMES} from '../src/scene';

const params = new URLSearchParams(location.search);
const log = (msg: string) => {
  fetch('/log', {method: 'POST', body: String(msg)}).catch(() => {});
};

const SCALE = Math.max(0.25, Math.min(1, Number(params.get('scale') || 1)));
const OUT_W = Math.round(1920 * SCALE);
const OUT_H = Math.round(1080 * SCALE);
const QUALITY = Math.max(0.5, Math.min(0.98, Number(params.get('q') || 0.94)));
const LABEL = params.get('label') || '';

function parseFrames(): number[] {
  const raw = params.get('frames');
  if (!raw || raw === 'all') {
    const from = Math.max(0, Math.min(TOTAL_FRAMES - 1, Math.floor(Number(params.get('from') || 0))));
    return Array.from({length: TOTAL_FRAMES - from}, (_, i) => i + from);
  }
  return raw
    .split(',')
    .map((s) => Number(s.trim()))
    .filter((n) => Number.isFinite(n))
    .map((n) => Math.max(0, Math.min(TOTAL_FRAMES - 1, Math.round(n))));
}

async function postFrame(i: number, blob: Blob): Promise<void> {
  let lastErr: unknown = null;
  for (let attempt = 0; attempt < 4; attempt++) {
    try {
      const resp = await fetch(`/frame?i=${i}`, {method: 'POST', body: blob});
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      return;
    } catch (err) {
      lastErr = err;
      await new Promise((r) => setTimeout(r, 250 * (attempt + 1)));
    }
  }
  throw lastErr;
}

async function main() {
  log(`bake boot scale=${SCALE} out=${OUT_W}x${OUT_H} q=${QUALITY} ${LABEL}`);
  const canvas = document.createElement('canvas');
  canvas.width = OUT_W;
  canvas.height = OUT_H;
  canvas.style.width = '100vw';
  canvas.style.height = 'auto';
  document.body.style.margin = '0';
  document.body.style.background = '#000';
  document.body.appendChild(canvas);

  const renderer = new THREE.WebGLRenderer({
    canvas,
    antialias: true,
    alpha: false,
    powerPreference: 'high-performance',
    preserveDrawingBuffer: true, // required so canvas.toBlob() captures the frame
  });
  renderer.setPixelRatio(1);
  renderer.setSize(OUT_W, OUT_H, false);
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.05;
  renderer.outputColorSpace = THREE.SRGBColorSpace;
  renderer.shadowMap.enabled = true;
  renderer.shadowMap.type = THREE.PCFSoftShadowMap;

  const gl = renderer.getContext();
  log(`GL ${gl.getParameter(gl.VERSION)} | ${gl.getParameter(gl.RENDERER)}`);

  const scene = new THREE.Scene();
  const camera = new THREE.PerspectiveCamera(31, OUT_W / OUT_H, 0.1, 140);
  const director = await createDirector(renderer, scene, camera);
  if (director.debugInfo) log(`director ready ${JSON.stringify(director.debugInfo())}`);

  const frames = parseFrames();
  const resume = params.get('resume') === '1' || frames[0] > 0;
  await fetch('/reset', {method: 'POST', body: JSON.stringify({total: frames.length, clean: !resume})});
  log(`rendering ${frames.length} frames (${frames[0]}..${frames[frames.length - 1]}) -> ${OUT_W}x${OUT_H} @ q${QUALITY}${resume ? ' [resume]' : ''}`);

  const t0 = performance.now();
  for (let n = 0; n < frames.length; n++) {
    const f = frames[n];
    director.renderFrame(f);
    const blob: Blob = await new Promise((resolve, reject) => {
      canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('toBlob failed'))), 'image/jpeg', QUALITY);
    });
    await postFrame(f, blob);
    const elapsed = (performance.now() - t0) / 1000;
    if (n === 0 || (n + 1) % 5 === 0 || n === frames.length - 1) {
      const rate = (n + 1) / elapsed;
      const eta = (frames.length - n - 1) / Math.max(rate, 0.001);
      log(
        `progress ${n + 1}/${frames.length} f=${f} ${(elapsed / 60).toFixed(1)}min elapsed ~${(eta / 60).toFixed(1)}min left ${(blob.size / 1024).toFixed(0)}KB`,
      );
      document.title = `BAKE ${n + 1}/${frames.length}`;
    }
    // Let the compositor breathe between frames.
    if (n % 2 === 0) await new Promise((r) => setTimeout(r, 0));
  }
  await fetch('/done', {method: 'POST', body: JSON.stringify({total: frames.length, seconds: (performance.now() - t0) / 1000})});
  log(`bake complete ${frames.length} frames in ${((performance.now() - t0) / 60000).toFixed(1)} min`);
  document.title = 'BAKE DONE';
}

main().catch((err) => {
  log('BAKE ERROR ' + (err && (err.stack || err.message || err)));
  document.title = 'BAKE ERROR';
});
