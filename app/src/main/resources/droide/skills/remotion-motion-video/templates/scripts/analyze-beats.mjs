#!/usr/bin/env node
// analyze-beats.mjs — beat map from an audio file (needs ffmpeg; no npm dependencies).
//
//   node scripts/analyze-beats.mjs <audio> <out.json> [--fps=30] [--min-bpm=70] [--max-bpm=190] [--tightness=100]
//
// Method: STFT spectral flux (log magnitude) → tempo from autocorrelation (log-gaussian prior
// around 120 BPM) → dynamic-programming beat tracker (Ellis 2007), which follows tempo drift
// (live drums, dangdut, rubato) instead of forcing a fixed grid. Also writes onsets, kick/snare
// hits and per-video-frame band envelopes (low/mid/high, 0..1) to drive motion.
// ALWAYS check the result by ear/eye: render a click-track preview (see references/beat-sync.md).
import {execFileSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const [, , input, output = 'src/data/beats.json', ...rest] = process.argv;
if (!input) {
  console.error('usage: node scripts/analyze-beats.mjs <audio> <out.json> [--fps=30]');
  process.exit(2);
}
const opt = Object.fromEntries(rest.map((a) => a.replace(/^--/, '').split('=')));
const FPS = Number(opt.fps ?? 30);
const MIN_BPM = Number(opt['min-bpm'] ?? 70);
const MAX_BPM = Number(opt['max-bpm'] ?? 190);
const TIGHT = Number(opt.tightness ?? 100);
const SR = 22050;
const NFFT = 1024;
const HOP = 256;

const raw = execFileSync('ffmpeg', ['-v', 'error', '-i', input, '-ac', '1', '-ar', String(SR), '-f', 'f32le', '-'], {maxBuffer: 1 << 30});
const x = new Float32Array(raw.buffer, raw.byteOffset, raw.byteLength / 4);
const duration = x.length / SR;

// ---- FFT (iterative radix-2) ----
const rev = new Uint32Array(NFFT);
for (let i = 0, bits = Math.log2(NFFT); i < NFFT; i++) {
  let r = 0;
  for (let b = 0; b < bits; b++) r |= ((i >> b) & 1) << (bits - 1 - b);
  rev[i] = r;
}
const win = Float32Array.from({length: NFFT}, (_, i) => 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / NFFT));
const re = new Float64Array(NFFT);
const im = new Float64Array(NFFT);
const fft = () => {
  for (let i = 0; i < NFFT; i++) if (i < rev[i]) {
    [re[i], re[rev[i]]] = [re[rev[i]], re[i]];
    [im[i], im[rev[i]]] = [im[rev[i]], im[i]];
  }
  for (let size = 2; size <= NFFT; size <<= 1) {
    const half = size >> 1;
    const step = (-2 * Math.PI) / size;
    for (let s = 0; s < NFFT; s += size) for (let k = 0; k < half; k++) {
      const wr = Math.cos(step * k);
      const wi = Math.sin(step * k);
      const a = s + k;
      const b = a + half;
      const tr = wr * re[b] - wi * im[b];
      const ti = wr * im[b] + wi * re[b];
      re[b] = re[a] - tr;
      im[b] = im[a] - ti;
      re[a] += tr;
      im[a] += ti;
    }
  }
};

const nFrames = Math.max(1, Math.floor((x.length - NFFT) / HOP) + 1);
const BINS = NFFT / 2;
const binHz = SR / NFFT;
const bLow = Math.ceil(150 / binHz);
const bMid = Math.ceil(2000 / binHz);
const bHigh = Math.ceil(4000 / binHz);
const flux = new Float64Array(nFrames);
const fLow = new Float64Array(nFrames);
const fMid = new Float64Array(nFrames);
const fHigh = new Float64Array(nFrames);
let prev = new Float64Array(BINS);
for (let f = 0; f < nFrames; f++) {
  const o = f * HOP;
  for (let i = 0; i < NFFT; i++) {
    re[i] = (x[o + i] ?? 0) * win[i];
    im[i] = 0;
  }
  fft();
  const cur = new Float64Array(BINS);
  let s = 0, l = 0, m = 0, h = 0;
  for (let k = 1; k < BINS; k++) {
    cur[k] = Math.log1p(100 * Math.hypot(re[k], im[k]));
    const d = Math.max(0, cur[k] - prev[k]);
    s += d;
    if (k < bLow) l += d;
    else if (k < bMid) m += d;
    else if (k >= bHigh) h += d;
  }
  flux[f] = s; fLow[f] = l; fMid[f] = m; fHigh[f] = h;
  prev = cur;
}
// Flux peaks a little before the attack reaches the window centre; 0.75·NFFT was calibrated
// on synthetic kicks (error < 5 ms at 22.05 kHz / hop 256).
const frameT = (f) => (f * HOP + NFFT * 0.75) / SR;
const rate = SR / HOP; // onset frames per second

// ---- normalise onset envelope: remove local mean, unit std ----
const detrend = (a, w = Math.round(rate * 0.4)) => {
  const out = new Float64Array(a.length);
  let acc = 0;
  const q = [];
  for (let i = 0; i < a.length; i++) {
    acc += a[i]; q.push(a[i]);
    if (q.length > w) acc -= q.shift();
    out[i] = Math.max(0, a[i] - acc / q.length);
  }
  let mean = 0; for (const v of out) mean += v; mean /= out.length;
  let sd = 0; for (const v of out) sd += (v - mean) ** 2; sd = Math.sqrt(sd / out.length) || 1;
  return out.map((v) => v / sd);
};
const env = detrend(flux);

// ---- tempo: autocorrelation with log-gaussian prior around 120 BPM ----
const minLag = Math.floor((60 / MAX_BPM) * rate);
const maxLag = Math.ceil((60 / MIN_BPM) * rate);
const ac = new Float64Array(maxLag + 2);
for (let lag = minLag; lag <= maxLag + 1; lag++) {
  let s = 0;
  for (let i = lag; i < env.length; i++) s += env[i] * env[i - lag];
  ac[lag] = s / (env.length - lag);
}
let best = minLag, bestV = -Infinity;
for (let lag = minLag; lag <= maxLag; lag++) {
  const bpm = (60 * rate) / lag;
  const w = Math.exp(-0.5 * (Math.log2(bpm / 120) / 0.9) ** 2);
  const v = ac[lag] * w;
  if (v > bestV) { bestV = v; best = lag; }
}
// parabolic refinement
const y0 = ac[best - 1] ?? ac[best], y1 = ac[best], y2 = ac[best + 1] ?? ac[best];
const period = best + (y0 - y2) / (2 * (y0 - 2 * y1 + y2) || 1) * 1;
const P = Number.isFinite(period) && Math.abs(period - best) < 1 ? period : best;

// ---- dynamic programming beat tracker ----
const n = env.length;
const score = new Float64Array(n);
const back = new Int32Array(n).fill(-1);
for (let t = 0; t < n; t++) {
  let bestPrev = -1, bestS = 0;
  const lo = Math.max(0, Math.round(t - 2 * P));
  const hi = Math.round(t - P / 2);
  for (let p = lo; p <= hi; p++) {
    const s = score[p] - TIGHT * Math.log((t - p) / P) ** 2 * 0.01 * Math.max(1, P / 10);
    if (bestPrev < 0 || s > bestS) { bestS = s; bestPrev = p; }
  }
  score[t] = env[t] + (bestPrev >= 0 ? Math.max(0, bestS) : 0);
  back[t] = bestS > 0 ? bestPrev : -1;
}
let end = n - 1, endS = -Infinity;
for (let t = Math.max(0, Math.floor(n - P)); t < n; t++) if (score[t] > endS) { endS = score[t]; end = t; }
const beatFrames = [];
for (let t = end; t >= 0; t = back[t]) beatFrames.push(t);
beatFrames.reverse();
// drop leading beats in silence (before the music really starts)
const energyAt = (f) => flux[f] ?? 0;
const fluxMax = Math.max(...flux);
while (beatFrames.length > 4 && energyAt(beatFrames[0]) < fluxMax * 0.02) beatFrames.shift();
const beats = beatFrames.map(frameT);

// ---- onsets & hits (peak picking with adaptive threshold) ----
const peaks = (a, k = 1.2, minGap = 0.09) => {
  const out = [];
  const w = Math.round(rate * 0.25);
  let last = -1e9;
  const max = Math.max(...a) || 1;
  for (let i = 1; i < a.length - 1; i++) {
    if (!(a[i] >= a[i - 1] && a[i] > a[i + 1])) continue;
    let m = 0, c = 0;
    for (let j = Math.max(0, i - w); j < Math.min(a.length, i + w); j++) { m += a[j]; c++; }
    m /= c;
    let sd = 0;
    for (let j = Math.max(0, i - w); j < Math.min(a.length, i + w); j++) sd += (a[j] - m) ** 2;
    sd = Math.sqrt(sd / c);
    if (a[i] > m + k * sd && a[i] > max * 0.08 && frameT(i) - last >= minGap) {
      out.push({t: +frameT(i).toFixed(4), s: +(a[i] / max).toFixed(3)});
      last = frameT(i);
    }
  }
  return out;
};
const onsets = peaks(env, 1.0);
const kicks = peaks(detrend(fLow), 1.3, 0.12).filter((p) => p.s > 0.2).map((p) => p.t);
const snares = peaks(detrend(fMid.map((v, i) => v + fHigh[i])), 1.3, 0.12).filter((p) => p.s > 0.25).map((p) => p.t);

// ---- downbeat guess: beat phase (of 4) with most low-band energy ----
const lowNorm = detrend(fLow);
let bestPhase = 0, bestPh = -1;
for (let ph = 0; ph < 4; ph++) {
  let s = 0;
  for (let i = ph; i < beatFrames.length; i += 4) s += lowNorm[beatFrames[i]] ?? 0;
  if (s > bestPh) { bestPh = s; bestPhase = ph; }
}
const downbeats = [];
for (let i = bestPhase; i < beats.length; i += 4) downbeats.push(i);

// ---- per-video-frame envelopes ----
const perFrame = (a) => {
  const nv = Math.ceil(duration * FPS);
  const outv = new Array(nv).fill(0);
  for (let f = 0; f < a.length; f++) {
    const vf = Math.floor(frameT(f) * FPS);
    if (vf >= 0 && vf < nv) outv[vf] = Math.max(outv[vf], a[f]);
  }
  const sorted = [...outv].sort((p, q) => p - q);
  const p99 = sorted[Math.floor(sorted.length * 0.99)] || 1;
  return outv.map((v) => +Math.min(1, v / p99).toFixed(3));
};

// ---- fixed grid fit (steady-tempo music): period from beat intervals, phase from kicks ----
const intervals0 = beats.slice(1).map((b, i) => b - beats[i]).sort((p, q) => p - q);
const per = intervals0[Math.floor(intervals0.length / 2)] ?? P / rate;
const phaseSrc = kicks.length >= 4 ? kicks : beats;
// least-squares line through (beat index, time): index from rounding to the rough period
let gPer = per, gOff = phaseSrc[0] ?? 0;
for (let iter = 0; iter < 3; iter++) {
  const idx = phaseSrc.map((t) => Math.round((t - gOff) / gPer));
  const mI = idx.reduce((a, b) => a + b, 0) / idx.length;
  const mT = phaseSrc.reduce((a, b) => a + b, 0) / phaseSrc.length;
  let num = 0, den = 0;
  idx.forEach((k, j) => { num += (k - mI) * (phaseSrc[j] - mT); den += (k - mI) ** 2; });
  if (den > 0) { gPer = num / den; gOff = mT - gPer * mI; }
}
const ph = ((gOff % gPer) + gPer) % gPer;
const grid = {bpm: +(60 / gPer).toFixed(3), offset: +ph.toFixed(4), note: 'beat n = offset + n*60/bpm (least-squares fit on kicks); use for steady-tempo music'};

const intervals = beats.slice(1).map((b, i) => b - beats[i]).sort((p, q) => p - q);
const median = intervals[Math.floor(intervals.length / 2)] ?? P / rate;
const result = {
  bpm: +(60 / median).toFixed(2),
  offset: +(beats[0] ?? 0).toFixed(4),
  beats: beats.map((b) => +b.toFixed(4)),
  downbeats,
  grid,
  onsets,
  kicks,
  snares,
  env: {fps: FPS, low: perFrame(fLow), mid: perFrame(fMid), high: perFrame(fHigh)},
  duration: +duration.toFixed(3),
  analysis: {source: path.basename(input), sr: SR, hop: HOP, method: 'spectral-flux + autocorr tempo + DP beat tracking', tempoEstimate: +((60 * rate) / P).toFixed(2)},
};
fs.mkdirSync(path.dirname(output), {recursive: true});
fs.writeFileSync(output, JSON.stringify(result));
console.log(`${input}: ${result.bpm} BPM (autocorr ${result.analysis.tempoEstimate}), ${beats.length} beats from ${result.offset}s, ${kicks.length} kicks, ${snares.length} snares, ${onsets.length} onsets → ${output}`);
