// Procedural soundtrack for "ROSSO CORSA — The Art of Speed".
// 24 s, 48 kHz stereo, 120 BPM from the reveal (3.5 s). No external samples.
// Usage: node scripts/make-audio.mjs public/audio/rosso-corsa.wav
import fs from 'node:fs';
import path from 'node:path';

const SR = 48000;
const DUR = 24;
const N = SR * DUR;
const TAU = Math.PI * 2;
const BEAT = 0.5;
const T0 = 3.5; // reveal downbeat / frame 105

const outFile = process.argv[2] || 'public/audio/rosso-corsa.wav';

const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
const lerp = (a, b, t) => a + (b - a) * t;
const midi = (n) => 440 * Math.pow(2, (n - 69) / 12);

// Deterministic RNG
let rngState = 0x9e3779b9;
const rnd = () => {
  rngState ^= rngState << 13;
  rngState ^= rngState >>> 17;
  rngState ^= rngState << 5;
  return ((rngState >>> 0) / 4294967296) * 2 - 1;
};

// ---------------------------------------------------------------------------
// Buses
// ---------------------------------------------------------------------------
const mkBus = () => ({l: new Float64Array(N), r: new Float64Array(N)});
const drums = mkBus();
const bass = mkBus();
const pads = mkBus();
const arp = mkBus();
const lead = mkBus();
const engine = mkBus();
const fx = mkBus();
const wet = mkBus();
const hi = mkBus(); // bright airy elements sent to reverb

const at = (bus, i, v, pL = 0.5) => {
  if (i < 0 || i >= N) return;
  const gl = Math.cos((pL * Math.PI) / 2);
  const gr = Math.sin((pL * Math.PI) / 2);
  bus.l[i] += v * gl;
  bus.r[i] += v * gr;
};

const polyBlep = (t, dt) => {
  if (t < dt) {
    const x = t / dt;
    return x + x - x * x - 1;
  }
  if (t > 1 - dt) {
    const x = (t - 1) / dt;
    return x * x + x + x + 1;
  }
  return 0;
};

// ---------------------------------------------------------------------------
// Drums & impacts
// ---------------------------------------------------------------------------
function kick(t0, gain = 1, tone = 46, decay = 7.5, click = 0.35) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(0.62 * SR);
  let ph = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const f = tone + 105 * Math.exp(-t * 30) + 22 * Math.exp(-t * 7);
    ph += (TAU * f) / SR;
    const env = Math.min(1, t / 0.0025) * Math.exp(-t * decay);
    const body = Math.sin(ph) * env;
    const cl = rnd() * Math.exp(-t * 240) * click * Math.min(1, t / 0.0008);
    const v = (body + cl) * gain;
    at(drums, start + i, v, 0.5);
  }
}

function snare(t0, gain = 0.5, bright = 1) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(0.32 * SR);
  let lp = 0;
  let hp = 0;
  let ph = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const n = rnd();
    // crude bandpass: hp after lp
    lp += 0.55 * (n - lp);
    hp = 0.92 * (hp + lp - (lpPrev(lp, i, t0) ?? 0));
    const env = Math.min(1, t / 0.001) * Math.exp(-t * 19);
    const env2 = Math.exp(-t * 34);
    ph += (TAU * (188 + 40 * Math.exp(-t * 40))) / SR;
    const tone = Math.sin(ph) * env2 * 0.7;
    const noise = (n - lp * 0.55) * env * 0.95 * bright;
    const v = (tone * 0.5 + noise * 0.62 + hp * 0.04) * gain;
    at(drums, start + i, v, 0.5);
    at(wet, start + i, v * 0.35, 0.45);
  }
}
// tiny helper to avoid noisy HP in snare (state per call replaced below)
const lpState = new WeakMap();
function lpPrev(_v, _i, _t0) {
  return 0;
}

function snareClean(t0, gain = 0.5, bright = 1) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(0.36 * SR);
  let low = 0;
  let band = 0;
  let ph = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const n = rnd();
    low += 0.38 * (n - low);
    band += 0.46 * (n - low - band); // bandpass-ish around 2-3 kHz
    const env = Math.min(1, t / 0.0012) * Math.exp(-t * 17);
    ph += (TAU * (182 + 55 * Math.exp(-t * 42))) / SR;
    const tone = Math.sin(ph) * Math.exp(-t * 30) * 0.55;
    const clap = band * env * 1.9 * bright;
    const v = (tone * 0.55 + clap * 0.55) * gain;
    at(drums, start + i, v, 0.5);
    at(wet, start + i, v * 0.42, 0.46);
  }
}

function hat(t0, gain = 0.2, decay = 95, pan = 0.55) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor((5.5 / Math.max(decay, 30)) * SR);
  let prev = 0;
  let hp = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const n = rnd();
    hp += 0.62 * (n - prev);
    prev = n;
    const v = (n - prev * 0.98 + hp * 0.45) * Math.min(1, t / 0.0006) * Math.exp(-t * decay) * gain;
    at(drums, start + i, v, pan);
  }
}

function impact(t0, strength = 1, opts = {}) {
  const {sub = 1, noise = 0.5, tail = 2.4, startF = 86, endF = 34, pan = 0.5} = opts;
  const start = Math.floor(t0 * SR);
  const len = Math.floor((tail + 0.5) * SR);
  let ph = 0;
  let low = 0;
  let low2 = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const f = endF + (startF - endF) * Math.exp(-t * 4.2);
    ph += (TAU * f) / SR;
    const subEnv = Math.min(1, t / 0.004) * Math.exp(-t * (3.2 / tail));
    const subv = Math.sin(ph) * subEnv * strength * 0.85 * sub;
    const n = rnd();
    low += 0.06 * (n - low);
    low2 += 0.014 * (n - low2);
    const nEnv = Math.min(1, t / 0.004) * Math.exp(-t * 4.8) * strength;
    const nv = (low * 1.8 + low2 * 3.6 + n * Math.exp(-t * 42) * 0.22) * nEnv * noise;
    const v = subv + nv;
    at(fx, start + i, v, pan);
    at(wet, start + i, nv * 0.55, 0.35 + 0.3 * (i % 2));
  }
}

function riser(tEnd, dur, gain = 0.28, f0 = 320, f1 = 5200, pan = 0.5) {
  const start = Math.floor((tEnd - dur) * SR);
  const len = Math.floor(dur * SR);
  let low = 0;
  let band = 0;
  let ph = 0;
  for (let i = 0; i < len; i++) {
    const x = i / len;
    const t = i / SR;
    const f = f0 * Math.pow(f1 / f0, Math.pow(x, 1.4));
    const w = (TAU * f) / SR;
    // state-variable bandpass
    low += w * 0.5 * band;
    const high = rnd() - low - 0.38 * band;
    band += w * 0.5 * high;
    const env = Math.pow(x, 2.1) * (1 - Math.pow(x, 24)) * Math.min(1, t / 0.02);
    // rising tone under the noise
    ph += (TAU * (110 * Math.pow(4.0, x))) / SR;
    const tone = Math.sin(ph) * 0.12;
    const v = (band * 0.55 + tone) * env * gain;
    at(fx, start + i, v, pan);
    at(wet, start + i, v * 0.3, pan);
  }
}

function whoosh(t0, dur, gain = 0.3, f0 = 3200, f1 = 280, panFrom = 0.2, panTo = 0.8) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(dur * SR);
  let low = 0;
  let band = 0;
  for (let i = 0; i < len; i++) {
    const x = i / len;
    const f = f0 * Math.pow(f1 / f0, x);
    const w = (TAU * f) / SR;
    low += w * 0.5 * band;
    const high = rnd() - low - 0.5 * band;
    band += w * 0.5 * high;
    const env = Math.sin(Math.PI * Math.pow(x, 0.72)) ** 1.4;
    const v = band * env * gain;
    at(fx, start + i, v, lerp(panFrom, panTo, x));
  }
}

// ---------------------------------------------------------------------------
// Tonal instruments
// ---------------------------------------------------------------------------
function renderPad(t0, t1, notes, gain = 0.16, attack = 0.45, release = 0.65) {
  const start = Math.floor((t0 - 0.06) * SR);
  const end = Math.floor((t1 + release) * SR);
  const total = end - start;
  for (let ni = 0; ni < notes.length; ni++) {
    const f = midi(notes[ni]);
    const voices = [-9, 0, 8];
    for (let vi = 0; vi < 3; vi++) {
      const det = Math.pow(2, voices[vi] / 1200);
      const df = (f * det) / SR;
      const pan = clamp(0.5 + (ni - (notes.length - 1) / 2) * 0.09 + (vi - 1) * 0.11, 0.12, 0.88);
      let ph = (ni * 0.173 + vi * 0.311) % 1;
      // one-pole lowpass per voice, slightly open per note
      const lpA = 1 - Math.exp((-TAU * (1350 + ni * 210)) / SR);
      let lp = 0;
      for (let i = 0; i < total; i++) {
        const sIdx = start + i;
        if (sIdx < 0) continue;
        if (sIdx >= N) break;
        const tAbs = sIdx / SR;
        // envelope
        let env;
        if (tAbs < t0) env = Math.max(0, 1 - (t0 - tAbs) / 0.08) * 0.0;
        else if (tAbs < t0 + attack) {
          const u = (tAbs - t0) / attack;
          env = u * u * (3 - 2 * u);
        } else if (tAbs <= t1) env = 1;
        else {
          const u = clamp((tAbs - t1) / release);
          env = Math.pow(1 - u, 2.2);
        }
        // slow shimmer
        env *= 0.9 + 0.1 * Math.sin(TAU * 0.21 * tAbs + ni * 1.7);
        const dt = df;
        ph += dt;
        if (ph >= 1) ph -= 1;
        const saw = 2 * ph - 1 - polyBlep(ph, dt);
        // triangle-ish fundamental gives body
        const tri = 1 - 4 * Math.abs(ph - 0.5);
        const raw = saw * 0.72 + tri * 0.28;
        lp += lpA * (raw - lp);
        const v = lp * env * gain * 0.33;
        at(pads, sIdx, v, pan);
        at(wet, sIdx, v * 0.34, 1 - pan * 0.7);
      }
    }
  }
}

function renderBass(t0, dur, note, gain = 0.42, sawMix = 0.25, cutoff = 420) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(dur * SR);
  const f = midi(note);
  const dt = f / SR;
  let ph = 0;
  let ph2 = 0;
  let lp = 0;
  const lpA = 1 - Math.exp((-TAU * cutoff) / SR);
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const env = Math.min(1, t / 0.012) * Math.exp(-t * 2.8) * Math.min(1, (dur - t) / 0.05);
    ph += dt;
    if (ph >= 1) ph -= 1;
    ph2 += dt * 0.5;
    if (ph2 >= 1) ph2 -= 1;
    const sine = Math.sin(TAU * ph);
    const saw = 2 * ph - 1 - polyBlep(ph, dt);
    lp += lpA * (saw - lp);
    const sub = Math.sin(TAU * ph2) * 0.42;
    const v = (sine * 0.7 + lp * sawMix + sub) * env * gain;
    at(bass, start + i, v, 0.5);
  }
}

function renderPluck(t0, note, gain = 0.18, decay = 11, pan = 0.5, dur = 0.5) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(dur * SR);
  const f = midi(note);
  const dt = f / SR;
  let ph = 0;
  let lp = 0;
  let lp2 = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const env = Math.min(1, t / 0.003) * Math.exp(-t * decay);
    ph += dt;
    if (ph >= 1) ph -= 1;
    const saw = 2 * ph - 1 - polyBlep(ph, dt);
    const c = 1700 + 3800 * Math.exp(-t * 24);
    const a = 1 - Math.exp((-TAU * c) / SR);
    lp += a * (saw - lp);
    lp2 += a * (lp - lp2);
    const sine = Math.sin(TAU * ph) * 0.45;
    const v = (lp2 * 0.7 + sine) * env * gain;
    at(arp, start + i, v, pan);
    at(wet, start + i, v * 0.32, 1 - pan * 0.7);
  }
}

function renderLead(t0, dur, note, gain = 0.12, pan = 0.5, vib = 0.004) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor((dur + 0.28) * SR);
  const f = midi(note);
  let ph1 = 0;
  let ph2 = 0;
  let lp = 0;
  let lp2 = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    let env;
    if (t < 0.06) env = Math.sin((t / 0.06) * Math.PI * 0.5);
    else if (t < dur) env = 0.85 + 0.15 * (t / Math.max(dur, 0.01));
    else env = Math.pow(1 - clamp((t - dur) / 0.28), 1.8);
    env *= Math.min(1, t / 0.0015);
    const vibrato = vib * Math.sin(TAU * 5.1 * t) * clamp((t - 0.12) * 2);
    const fr = f * (1 + vibrato);
    const dt = fr / SR;
    ph1 += dt * Math.pow(2, 5 / 1200);
    if (ph1 >= 1) ph1 -= 1;
    ph2 += dt * Math.pow(2, -5 / 1200);
    if (ph2 >= 1) ph2 -= 1;
    const saw1 = 2 * ph1 - 1 - polyBlep(ph1, dt);
    const saw2 = 2 * ph2 - 1 - polyBlep(ph2, dt);
    const tri = 1 - 4 * Math.abs((ph1 + 0.25) % 1 - 0.5);
    const raw = (saw1 + saw2) * 0.38 + tri * 0.45;
    const c = 1500 + 500 * Math.sin(TAU * 0.33 * t + note);
    const a = 1 - Math.exp((-TAU * c) / SR);
    lp += a * (raw - lp);
    lp2 += a * (lp - lp2);
    const v = lp2 * env * gain;
    at(lead, start + i, v, pan);
    at(wet, start + i, v * 0.44, 1 - pan * 0.65);
  }
}

function bell(t0, note, gain = 0.1, pan = 0.5, decay = 3.2) {
  const start = Math.floor(t0 * SR);
  const len = Math.floor(2.8 * SR);
  const f = midi(note);
  const partials = [
    [1, 1, 1],
    [2.01, 0.38, 1.6],
    [3.02, 0.2, 2.4],
    [4.07, 0.12, 3.4],
    [5.3, 0.07, 4.8],
  ];
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    let s = 0;
    for (const [ratio, amp, dec] of partials) {
      s += Math.sin(TAU * f * ratio * t) * amp * Math.exp(-t * decay * dec);
    }
    const v = s * Math.min(1, t / 0.002) * gain;
    at(hi, start + i, v, pan);
    at(wet, start + i, v * 0.65, 1 - pan * 0.6);
  }
}

// ---------------------------------------------------------------------------
// Engine synthesis (V12-ish pulse train + intake noise)
// ---------------------------------------------------------------------------
function engineRun(tStart, tEnd, freqFn, gainFn, opts = {}) {
  const {bright = 1, octave = 1, sub = 0.25} = opts;
  const s0 = Math.floor(tStart * SR);
  const s1 = Math.floor(tEnd * SR);
  let ph = 0;
  let lp = 0;
  let lp2 = 0;
  let nlp = 0;
  let prev = 0;
  for (let i = s0; i < s1; i++) {
    const tAbs = i / SR;
    const t = tAbs - tStart;
    const f = freqFn(t, tAbs) * octave;
    const g = gainFn(t, tAbs);
    if (g <= 0.0001) continue;
    ph += f / SR;
    if (ph >= 1) ph -= 1;
    // lumpy firing pulse: 6 pulses per cycle (V12)
    const pulse = Math.pow(0.5 + 0.5 * Math.sin(TAU * ph * 6), 2.0);
    const saw = 2 * ph - 1 - polyBlep(ph, f / SR);
    const sq = saw - (2 * ((ph + 0.5) % 1) - 1 - polyBlep((ph + 0.5) % 1, f / SR));
    const raw = (saw * 0.55 + sq * 0.22) * (0.45 + 0.55 * pulse);
    // intake / exhaust noise modulated by firing
    const n = rnd();
    nlp += 0.2 * (n - nlp);
    const nz = (n - nlp) * (0.35 + 0.65 * pulse);
    const c = (260 + f * 11) * bright;
    const a = 1 - Math.exp((-TAU * c) / SR);
    lp += a * (raw - lp);
    lp2 += a * (lp - lp2);
    const subOsc = Math.sin(TAU * ph) * sub;
    const harsh = 0.65 + 0.35 * Math.sin(TAU * ph * 12 + 0.8);
    const v = (lp2 * 0.9 + subOsc + nz * 0.3 * harsh) * g;
    const pan = 0.5 + 0.14 * Math.sin(TAU * 0.31 * tAbs);
    at(engine, i, v, pan);
  }
}

// ---------------------------------------------------------------------------
// Arrangement
// ---------------------------------------------------------------------------
const CHORDS = {
  Dm: {notes: [50, 57, 62, 65, 69], root: 38, arp: [62, 65, 69, 74, 77, 74, 69, 65]},
  Bb: {notes: [46, 53, 58, 62, 65], root: 34, arp: [58, 62, 65, 70, 74, 70, 65, 62]},
  F: {notes: [53, 60, 65, 69, 72], root: 41, arp: [65, 69, 72, 77, 81, 77, 72, 69]},
  C: {notes: [48, 55, 60, 64, 67], root: 36, arp: [60, 64, 67, 72, 76, 72, 67, 64]},
};

const PROG = [
  [3.5, 5.5, 'Dm'],
  [5.5, 7.5, 'Bb'],
  [7.5, 9.5, 'F'],
  [9.5, 11.5, 'C'],
  [11.5, 13.5, 'Dm'],
  [13.5, 15.5, 'Bb'],
  [15.5, 17.0, 'C'],
  [17.0, 19.2, 'F'],
  [19.2, 21.0, 'C'],
  [21.0, 24.5, 'Dm'],
];

// --- Intro (0 - 3.5 s) -----------------------------------------------------
// deep sub drone
for (let i = 0; i < Math.floor(3.7 * SR); i++) {
  const t = i / SR;
  const env = Math.pow(clamp(t / 1.2), 0.8) * (1 - Math.pow(clamp((t - 2.9) / 0.75), 1.6));
  const f = midi(26); // D1
  const lfo = 0.82 + 0.18 * Math.sin(TAU * 0.27 * t);
  const v = (Math.sin(TAU * f * t) * 0.72 + Math.sin(TAU * midi(38) * t + 0.3) * 0.28) * env * lfo * 0.4;
  at(bass, i, v, 0.5);
  at(fx, i, v * 0.2, 0.45);
}
// cold air / room tone with opening filter
{
  const len = Math.floor(3.6 * SR);
  let lp = 0, lp2 = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const env = Math.pow(clamp(t / 1.4), 1.2) * (1 - Math.pow(clamp((t - 2.7) / 0.9), 2.0));
    const c = 260 + 900 * Math.pow(clamp(t / 3.3), 2);
    const a = 1 - Math.exp((-TAU * c) / SR);
    const n = rnd();
    lp += a * (n - lp);
    lp2 += a * (lp - lp2);
    const v = lp2 * env * 0.55;
    at(fx, i, v, 0.32 + 0.3 * Math.sin(0.4 * t));
  }
}
// relay clicks & boot beeps
const clicks = [0.28, 0.52, 0.7, 0.86, 1.0, 1.12, 1.26, 1.42, 1.58, 1.7];
clicks.forEach((t0, k) => {
  const s = Math.floor(t0 * SR);
  const g = 0.09 + k * 0.008;
  for (let i = 0; i < 260; i++) {
    const t = i / SR;
    const n = rnd();
    const v = (n * Math.exp(-t * 520) + Math.sin(TAU * 1650 * t) * Math.exp(-t * 650) * 0.6) * g;
    at(drums, s + i, v, k % 2 ? 0.38 : 0.62);
  }
});
for (const [t0, f, g] of [[1.34, 880, 0.055], [1.48, 1174.7, 0.06], [2.13, 1760, 0.038]]) {
  const s = Math.floor(t0 * SR);
  for (let i = 0; i < 0.12 * SR; i++) {
    const t = i / SR;
    const env = Math.min(1, t / 0.005) * Math.exp(-t * 24);
    const v = Math.sin(TAU * f * t) * env * g;
    at(hi, s + i, v, 0.58);
    at(wet, s + i, v * 0.8, 0.4);
  }
}
// starter motor (0.62 - 1.86)
{
  const s = Math.floor(0.62 * SR);
  const len = Math.floor(1.26 * SR);
  let ph = 0, ph2 = 0, lp = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const x = i / len;
    const f = 245 + 130 * x + 22 * Math.sin(TAU * 13 * t) * x;
    ph += (TAU * f) / SR;
    ph2 += (TAU * f * 2.01) / SR;
    const am = 0.62 + 0.38 * Math.sign(Math.sin(TAU * 17 * t)) * 0.6;
    const saw = Math.sin(ph) + 0.45 * Math.sin(ph2) + 0.28 * Math.sin(2 * ph);
    lp += 0.22 * (saw - lp);
    const env = Math.pow(Math.sin(Math.PI * Math.pow(x, 0.85)), 0.8) * 0.13;
    const v = lp * am * env;
    at(engine, s + i, v, 0.5);
    at(hi, s + i, v * 0.25, 0.5);
  }
}
// engine catches and revs (1.82 - 3.62)
engineRun(
  1.8,
  3.7,
  (t) => {
    // catch → rev up → settle to idle → slight blip into downbeat
    if (t < 0.25) return 30 + 65 * Math.pow(t / 0.25, 0.7);
    if (t < 0.7) return 95 - 22 * ((t - 0.25) / 0.45);
    if (t < 1.45) return 73 + 3 * Math.sin(t * 18);
    return 73 + 28 * Math.pow(clamp((t - 1.45) / 0.35), 1.6);
  },
  (t) => {
    const att = clamp(t / 0.13);
    const settle = lerp(1, 0.48, clamp((t - 0.3) / 0.5));
    const rise = clamp((t - 1.5) / 0.35) * 0.35;
    const end = 1 - Math.pow(clamp((t - 1.78) / 0.12), 2);
    return (0.46 * settle + rise) * att * end;
  },
  {bright: 0.85, sub: 0.3},
);
// headlight flash: airy cymbal-like wash + sub punch + high shimmer at 2.133
impact(64 / 30, 0.42, {sub: 0.8, noise: 0.5, tail: 1.4, startF: 68, endF: 38});
{
  const t0 = 64 / 30;
  const s = Math.floor(t0 * SR);
  const len = Math.floor(1.9 * SR);
  let hp = 0, prev = 0, lp = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const n = rnd();
    hp += 0.82 * (n - prev);
    prev = n;
    lp += 0.08 * (n - lp);
    const env = Math.min(1, t / 0.01) * Math.exp(-t * 2.6);
    const v = ((n - prev + hp * 0.25) * 0.3 + lp * 0.35) * env * 0.24;
    at(hi, s + i, v, 0.42 + 0.25 * Math.exp(-t * 1.8));
  }
  // shimmering partials
  for (const [note, d] of [[86, 0], [93, 0.05], [98, 0.1]]) {
    const s2 = Math.floor((t0 + d) * SR);
    for (let i = 0; i < 1.4 * SR; i++) {
      const t = i / SR;
      const env = Math.min(1, t / 0.04) * Math.exp(-t * 3.4);
      const v = Math.sin(TAU * midi(note) * t) * env * 0.032;
      at(hi, s2 + i, v, 0.3 + (note % 3) * 0.2);
      at(wet, s2 + i, v * 0.9, 0.5);
    }
  }
}
riser(3.5, 1.15, 0.3, 260, 6800);
whoosh(0.55, 1.5, 0.07, 500, 2200, 0.65, 0.35);

// --- Impacts & transitions --------------------------------------------------
impact(3.5, 1.0, {sub: 1.15, noise: 0.72, tail: 3.0, startF: 92, endF: 36});
riser(8.0, 0.7, 0.11, 800, 4200, 0.4);
whoosh(7.82, 0.55, 0.26, 3400, 320, 0.22, 0.78);
impact(8.02, 0.42, {sub: 0.75, noise: 0.45, tail: 1.1, startF: 78, endF: 42});
whoosh(11.1, 0.45, 0.22, 3000, 420, 0.78, 0.2);
impact(11.2, 0.3, {sub: 0.55, noise: 0.35, tail: 0.9, startF: 72, endF: 44});
riser(12.5, 1.15, 0.28, 280, 7200, 0.48);
whoosh(12.28, 0.52, 0.3, 3200, 380, 0.3, 0.74);
impact(12.5, 0.92, {sub: 1.05, noise: 0.74, tail: 2.5, startF: 90, endF: 37});
riser(17.0, 1.25, 0.26, 300, 6200, 0.52);
whoosh(16.7, 0.6, 0.3, 3600, 300, 0.68, 0.28);
impact(17.0, 0.82, {sub: 1.2, noise: 0.55, tail: 3.2, startF: 76, endF: 34});
whoosh(20.45, 0.6, 0.3, 260, 4600, 0.26, 0.72);
impact(21.0, 1.05, {sub: 123, noise: 0.62, tail: 3.6, startF: 88, endF: 33, sub: 1.25});
{
  // final bright crash
  const s = Math.floor(21.0 * SR);
  const len = Math.floor(3.0 * SR);
  let prev = 0, hp = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const n = rnd();
    hp += 0.7 * (n - prev);
    prev = n;
    const env = Math.min(1, t / 0.008) * Math.exp(-t * 1.7);
    const v = (n - prev * 0.9 + hp * 0.35) * env * 0.15;
    at(hi, s + i, v, 0.38 + 0.25 * (i % 2));
  }
}

// --- Pads -------------------------------------------------------------------
for (const [t0, t1, name] of PROG) {
  let g = 0.15;
  if (t0 < 7.5) g = 0.15;
  else if (t0 < 12.5) g = 0.115;
  else if (t0 < 17.0) g = 0.125;
  else if (t0 < 21.0) g = 0.185;
  else g = 0.2;
  const notes = CHORDS[name].notes.slice();
  if (name === 'Dm' && t0 >= 21.0) notes.push(74, 81);
  renderPad(t0, Math.min(t1, 24.1), notes, g, t0 >= 21 ? 0.08 : 0.4, t0 >= 21 ? 1.4 : 0.65);
}
// High airy pad in emotion
renderPad(17.0, 21.0, [77, 81, 84], 0.055, 0.8, 1.0);
renderPad(21.0, 24.2, [86], 0.035, 0.5, 1.5);

// --- Bass -------------------------------------------------------------------
for (const [t0, t1, name] of PROG) {
  const root = CHORDS[name].root;
  const startBeat = Math.round((t0 - T0) / BEAT);
  const endT = Math.min(t1, 21.0);
  let g = 0.38;
  if (t0 < 7.5) g = 0.4;
  else if (t0 < 12.5) g = 0.34;
  else if (t0 < 17.0) g = 0.44;
  else if (t0 < 21.0) g = 0.38;
  else g = 0.3;
  for (let t = t0; t < endT - 0.01; t += BEAT) {
    const inVel = t >= 12.5 && t < 17.0;
    const inDetails = t >= 7.5 && t < 12.5;
    const inEmotion = t >= 17.0;
    if (inEmotion) {
      // long swelling bass notes (half-time)
      if (Math.abs((t - 17.0) % 1.0) < 0.01) {
        renderBass(t, 0.95, root, g * 0.92, 0.12, 280);
      }
    } else {
      renderBass(t, 0.46, root, g * (inDetails ? 0.92 : 1), inVel ? 0.38 : 0.24, inVel ? 520 : 380);
      if (inVel) {
        renderBass(t + 0.25, 0.22, root + 12, g * 0.5, 0.3, 620);
      }
    }
  }
  if (t0 >= 21.0) {
    renderBass(21.0, 2.6, root, 0.3, 0.1, 240);
  }
  void startBeat;
}
// intro pick-up bass pulse (heartbeat) 2.25, 2.75, 3.25
for (const t of [2.55, 2.86, 3.12, 3.33]) {
  kick(t, 0.45, 42, 9.5, 0.05);
}

// --- Drums ------------------------------------------------------------------
// Kick pattern
for (let k = 0; k < 36; k++) {
  const t = T0 + k * BEAT;
  let g = 0;
  if (t < 7.5) g = 0.82; // reveal
  else if (t < 12.5) g = (k % 2 === 0 ? 0.66 : 0.4) * (t >= 11.5 ? 1.15 : 1); // details
  else if (t < 16.99) g = 0.95; // velocity
  if (g > 0) kick(t, g, 46, 7.2, t >= 12.5 ? 0.4 : 0.3);
}
// velocity extra syncopated kicks
for (const t of [12.75, 13.25, 14.25, 14.75, 15.25, 16.25, 16.75]) {
  kick(t, 0.52, 50, 9.5, 0.25);
}
// halftime soft kicks in emotion
for (const t of [17.5, 18.5, 19.5, 20.5]) kick(t, 0.55, 42, 6.2, 0.12);
// snare/clap
for (let k = 0; k < 36; k++) {
  const t = T0 + k * BEAT;
  const isBack = k % 2 === 1;
  if (!isBack) continue;
  if (t < 7.5) snareClean(t, 0.38, 0.8);
  else if (t < 11.5) snareClean(t, t >= 9.5 ? 0.42 : 0.0, 0.85); // sparse in details
  else if (t < 16.99) {
    snareClean(t, 0.56, 1.05);
    // ghost / layered clap
    snareClean(t + 0.012, 0.3, 1.25);
  }
}
// fill into emotion & final
for (const [t, g] of [[16.75, 0.34], [16.875, 0.44], [20.75, 0.28], [20.875, 0.4]]) {
  snareClean(t, g, 1.0);
}
// hats: 16th notes
for (let step = 0; step < 36 * 4; step++) {
  const t = T0 + step * 0.125;
  if (t >= 20.98) break;
  const inSixteenth = step % 2 === 1;
  const off8 = step % 4 === 2;
  let g = 0;
  if (t < 7.5) g = off8 ? 0.16 : inSixteenth ? 0.085 : 0.11;
  else if (t < 12.5) g = off8 ? 0.13 : inSixteenth ? 0.055 : 0.085;
  else if (t < 17.0) g = off8 ? 0.24 : inSixteenth ? 0.12 : 0.15;
  if (g > 0) {
    hat(t, g, inSixteenth ? 140 : off8 ? 75 : 110, step % 2 ? 0.58 : 0.42);
    if (t >= 12.5 && t < 17.0 && off8) hat(t, 0.11, 26, 0.5); // open hat
  }
}
// shaker in emotion (8th notes, quiet)
for (let t = 17.25; t < 21.0; t += 0.25) hat(t, 0.055, 70, 0.62);

// --- Arpeggio ---------------------------------------------------------------
for (const [t0, t1, name] of PROG) {
  const chord = CHORDS[name];
  if (t0 >= 24) continue;
  if (t0 < 7.5) {
    // reveal: 8th notes, light
    for (let s = 0, t = t0; t < t1 - 0.02; s++, t += 0.25) {
      const n = chord.arp[s % chord.arp.length];
      renderPluck(t, n, 0.115, 12, s % 2 ? 0.4 : 0.6, 0.42);
    }
  } else if (t0 < 12.5) {
    // details: sparser, glassy
    for (let s = 0, t = t0; t < t1 - 0.02; s++, t += 0.25) {
      if (s % 4 === 1 || s % 4 === 3) continue;
      const n = chord.arp[(s * 2) % chord.arp.length] + 12;
      renderPluck(t, n, 0.075, 15, s % 2 ? 0.36 : 0.66, 0.45);
    }
  } else if (t0 < 17.0) {
    // velocity: driving 16ths
    for (let s = 0, t = t0; t < t1 - 0.02; s++, t += 0.125) {
      const n = chord.arp[s % chord.arp.length] + (s % 8 === 7 ? 12 : 0);
      renderPluck(t, n, 0.1 + (s % 4 === 0 ? 0.025 : 0), 13.5, s % 2 ? 0.38 : 0.62, 0.3);
    }
  } else if (t0 < 21.0) {
    // emotion: gentle quarter-note harp
    for (let s = 0, t = t0; t < t1 - 0.02; s++, t += 0.5) {
      const n = chord.arp[(s * 2 + 1) % chord.arp.length];
      renderPluck(t, n, 0.12, 8.5, s % 2 ? 0.62 : 0.38, 0.9);
    }
  }
}
// final sparkle arpeggio in D minor
for (const [k, [t, n, g]] of [
  [21.0, 74, 0.13],
  [21.25, 81, 0.09],
  [21.5, 77, 0.075],
  [22.0, 86, 0.07],
  [22.5, 81, 0.065],
  [23.0, 74, 0.06],
  [23.5, 86, 0.045],
].entries()) {
  renderPluck(t, n, g, 3.6, k % 2 ? 0.62 : 0.38, 1.6);
  bell(t, n + 12, g * 0.42, k % 2 ? 0.65 : 0.35, 3.2);
}
// little glass motif at reveal start
for (const [t, n, g] of [[3.5, 74, 0.1], [3.75, 81, 0.065], [4.25, 86, 0.05]]) {
  bell(t, n + 12, g, 0.6, 3.0);
}

// --- Lead melody ------------------------------------------------------------
const MELODY = [
  // reveal
  [3.5, 0.5, 74], [4.0, 0.25, 77], [4.25, 0.75, 81], [5.0, 0.5, 79], [5.5, 0.5, 77], [6.0, 0.5, 74], [6.5, 0.5, 77], [7.0, 0.5, 74],
  [7.5, 0.75, 72], [8.25, 0.25, 77], [8.5, 0.5, 81], [9.0, 0.5, 79],
  // reveal tail / details
  [9.5, 0.75, 76], [10.25, 0.25, 79], [10.5, 0.5, 76], [11.0, 0.5, 72],
  [11.5, 0.5, 74], [12.0, 0.25, 77], [12.25, 0.25, 81],
  // emotion
  [17.0, 1.0, 69], [18.0, 0.5, 72], [18.5, 1.0, 77], [19.5, 0.75, 79], [20.25, 0.25, 76], [20.5, 0.5, 72], [21.0, 2.2, 74],
];
// intensity per time
for (const [t, d, n] of MELODY) {
  let g = 0.1;
  if (t >= 7.5 && t < 12.5) g = 0.07;
  if (t >= 17.0) g = 0.135;
  if (t >= 21.0) g = 0.12;
  renderLead(t, d, n, g, 0.52, 0.0045);
}
// octave doubling in emotion
for (const [t, d, n] of [[17.0, 1.0, 81], [18.0, 0.5, 84], [18.5, 1.0, 89], [19.5, 0.75, 91], [20.25, 0.25, 88], [20.5, 0.5, 84], [21.0, 1.6, 86]]) {
  renderLead(t, d, n, 0.042, 0.42, 0.006);
}

// --- Velocity engine & details engine blips --------------------------------
// short rev blip on reveal detail transitions (8.02, 11.2)
engineRun(7.95, 8.75, (t) => 62 + 70 * Math.sin(Math.PI * clamp(t / 0.8)) ** 1.2, (t) => Math.sin(Math.PI * clamp(t / 0.8)) * 0.2, {bright: 1.0, sub: 0.25});
engineRun(11.14, 11.85, (t) => 70 + 64 * Math.sin(Math.PI * clamp(t / 0.7)) ** 1.2, (t) => Math.sin(Math.PI * clamp(t / 0.7)) * 0.2, {bright: 1.05, sub: 0.25});
// main velocity run 12.48 - 17.02 with 4 gear pulls
const GEARS = [
  [12.48, 13.62, 52, 112],
  [13.8, 14.86, 58, 120],
  [15.02, 16.02, 66, 128],
  [16.18, 17.02, 74, 138],
];
for (let gi = 0; gi < GEARS.length; gi++) {
  const [a, b, f0, f1] = GEARS[gi];
  engineRun(
    a,
    b + 0.05,
    (t) => {
      const x = clamp(t / (b - a));
      // strong mid-range torque curve + rev limiter flutter near the top
      const base = f0 + (f1 - f0) * Math.pow(x, 0.82);
      const limiter = x > 0.92 ? 1 - 0.055 * Math.sin((x - 0.92) * 260) : 1;
      return base * limiter;
    },
    (t) => {
      const x = clamp(t / (b - a));
      const inEnv = Math.min(1, t / 0.045);
      const outEnv = 1 - Math.pow(clamp((t - (b - a - 0.045)) / 0.075), 2);
      const swell = 0.5 + 0.32 * x + 0.1 * Math.sin(t * 38);
      return inEnv * outEnv * swell;
    },
    {bright: 1.05 + gi * 0.05, sub: 0.3, octave: 0.5},
  );
}
// Engine body an octave lower for weight
engineRun(12.48, 17.05, (t, ta) => {
  for (const [a, b, f0, f1] of GEARS) {
    if (ta >= a && ta <= b) return (f0 + (f1 - f0) * Math.pow(clamp((ta - a) / (b - a)), 0.82)) * 0.5;
  }
  return 40;
}, (t, ta) => {
  const x = clamp((ta - 12.48) / 4.54);
  return Math.min(1, t / 0.08) * (1 - Math.pow(clamp((ta - 16.96) / 0.09), 2)) * 0.42 * (0.75 + 0.25 * x);
}, {bright: 0.55, sub: 0.55});

// ---------------------------------------------------------------------------
// Post: sidechain duck, filtering, delay/reverb, master
// ---------------------------------------------------------------------------
const sidechain = (t) => {
  if (t < T0 - 0.001 || t >= 21.0) return 1;
  const phase = ((t - T0) % BEAT + BEAT) % BEAT;
  let duck = 0;
  if (t < 12.5) duck = 0.24;
  else if (t < 17.0) duck = 0.34;
  else duck = 0.15;
  return 1 - duck * Math.exp(-phase * 10.5);
};
for (let i = 0; i < N; i++) {
  const t = i / SR;
  const d = sidechain(t);
  pads.l[i] *= 0.55 + 0.45 * d;
  pads.r[i] *= 0.55 + 0.45 * d;
  arp.l[i] *= 0.7 + 0.3 * d;
  arp.r[i] *= 0.7 + 0.3 * d;
  bass.l[i] *= 0.78 + 0.22 * d;
  bass.r[i] *= 0.78 + 0.22 * d;
}

// Warm low-pass on pad bus (one-pole x2)
function lowpassBus(bus, cutoff, passes = 2) {
  const a = 1 - Math.exp((-TAU * cutoff) / SR);
  for (let p = 0; p < passes; p++) {
    let yl = 0, yr = 0;
    for (let i = 0; i < N; i++) {
      yl += a * (bus.l[i] - yl);
      yr += a * (bus.r[i] - yr);
      bus.l[i] = yl;
      bus.r[i] = yr;
    }
  }
}
function highpassBus(bus, cutoff) {
  const rc = 1 / (TAU * cutoff);
  const dt = 1 / SR;
  const a = rc / (rc + dt);
  let yl = 0, yr = 0, pxl = 0, pxr = 0;
  for (let i = 0; i < N; i++) {
    const xl = bus.l[i];
    const xr = bus.r[i];
    yl = a * (yl + xl - pxl);
    yr = a * (yr + xr - pxr);
    pxl = xl;
    pxr = xr;
    bus.l[i] = yl;
    bus.r[i] = yr;
  }
}
lowpassBus(pads, 2100, 2);
highpassBus(pads, 110);
lowpassBus(hi, 7800, 1);
highpassBus(hi, 220);
highpassBus(fx, 26);

// Ping-pong delay for the arp (dotted 8th, 0.375 s)
function pingPongDelay(bus, time, feedback, mix, darken = 3600) {
  const d = Math.floor(time * SR);
  const outL = new Float64Array(N);
  const outR = new Float64Array(N);
  let lpL = 0, lpR = 0;
  const a = 1 - Math.exp((-TAU * darken) / SR);
  for (let i = 0; i < N; i++) {
    const inMono = (bus.l[i] + bus.r[i]) * 0.5;
    const echoL = i >= d ? outR[i - d] : 0;
    const echoR = i >= d ? outL[i - d] : 0;
    lpL += a * (echoL - lpL);
    lpR += a * (echoR - lpR);
    outL[i] = inMono + lpL * feedback;
    outR[i] = inMono * 0.25 + lpR * feedback;
  }
  for (let i = d; i < N; i++) {
    bus.l[i] += outR[i - d] * mix;
    bus.r[i] += outL[i - d] * mix * 0.85;
  }
}
pingPongDelay(arp, 0.375, 0.34, 0.42, 4200);

// Multi-tap stereo "hall" for the wet send
function reverb(send, out, mix) {
  const tapsL = [
    [0.047, 0.42], [0.103, 0.34], [0.181, 0.27], [0.283, 0.21], [0.421, 0.16],
    [0.607, 0.12], [0.827, 0.085], [1.093, 0.06],
  ];
  const tapsR = [
    [0.061, 0.4], [0.127, 0.33], [0.211, 0.26], [0.317, 0.2], [0.463, 0.15],
    [0.661, 0.11], [0.887, 0.08], [1.169, 0.055],
  ];
  const a = 1 - Math.exp((-TAU * 3200) / SR);
  let lpL = 0, lpR = 0;
  // build wet into temp (send is modified in-place carefully: read from copies would be needed if feedback; taps are feed-forward)
  const sendL = Float64Array.from(send.l);
  const sendR = Float64Array.from(send.r);
  for (let i = 0; i < N; i++) {
    let accL = 0, accR = 0;
    for (const [dt, g] of tapsL) {
      const j = i - Math.floor(dt * SR);
      if (j >= 0) accL += sendR[j] * g + sendL[j] * g * 0.35;
    }
    for (const [dt, g] of tapsR) {
      const j = i - Math.floor(dt * SR);
      if (j >= 0) accR += sendL[j] * g + sendR[j] * g * 0.35;
    }
    lpL += a * (accL - lpL);
    lpR += a * (accR - lpR);
    out.l[i] += lpL * mix;
    out.r[i] += lpR * mix;
  }
}
reverb(wet, fx, 0.62);
reverb(wet, pads, 0.28);

// Merge buses
const mixL = new Float64Array(N);
const mixR = new Float64Array(N);
const addBus = (bus, gain) => {
  for (let i = 0; i < N; i++) {
    mixL[i] += bus.l[i] * gain;
    mixR[i] += bus.r[i] * gain;
  }
};
addBus(drums, 1.0);
addBus(bass, 0.95);
addBus(pads, 1.0);
addBus(arp, 0.95);
addBus(lead, 0.95);
addBus(engine, 0.9);
addBus(fx, 1.0);
addBus(hi, 0.95);

// Master fades, gentle high-pass, glue + soft clip, normalize
highpassBus({l: mixL, r: mixR}, 24); // note: creates copies, handled below instead
// (apply HP in place on raw arrays)
{
  const rc = 1 / (TAU * 24);
  const a = rc / (rc + 1 / SR);
  let yl = 0, yr = 0, pxl = 0, pxr = 0;
  for (let i = 0; i < N; i++) {
    const xl = mixL[i], xr = mixR[i];
    yl = a * (yl + xl - pxl);
    yr = a * (yr + xr - pxr);
    pxl = xl; pxr = xr;
    mixL[i] = yl; mixR[i] = yr;
  }
}
// fades
for (let i = 0; i < N; i++) {
  const t = i / SR;
  let fade = 1;
  if (t < 0.06) fade *= t / 0.06;
  if (t > 22.9) fade *= Math.pow(clamp((24.0 - t) / 1.1), 1.7);
  mixL[i] *= fade;
  mixR[i] *= fade;
}
// measure & normalize peak to 0.92 with a little saturation
let peak = 0;
let rms = 0;
for (let i = 0; i < N; i++) {
  peak = Math.max(peak, Math.abs(mixL[i]), Math.abs(mixR[i]));
  rms += mixL[i] * mixL[i] + mixR[i] * mixR[i];
}
rms = Math.sqrt(rms / (2 * N));
console.log(`raw peak=${peak.toFixed(3)} rms=${rms.toFixed(4)} (${(20 * Math.log10(rms)).toFixed(1)} dBFS)`);
const drive = 1.55 / peak;
const targetPeak = 0.9;
let peak2 = 0;
for (let i = 0; i < N; i++) {
  mixL[i] = Math.tanh(mixL[i] * drive);
  mixR[i] = Math.tanh(mixR[i] * drive);
  peak2 = Math.max(peak2, Math.abs(mixL[i]), Math.abs(mixR[i]));
}
const norm = targetPeak / peak2;
for (let i = 0; i < N; i++) {
  mixL[i] *= norm;
  mixR[i] *= norm;
}
// final stats
let rms2 = 0;
for (let i = 0; i < N; i++) rms2 += mixL[i] * mixL[i] + mixR[i] * mixR[i];
rms2 = Math.sqrt(rms2 / (2 * N));
console.log(`master peak=${targetPeak} rms=${rms2.toFixed(4)} (${(20 * Math.log10(rms2)).toFixed(1)} dBFS)`);

// ---------------------------------------------------------------------------
// WAV writer (16-bit PCM stereo)
// ---------------------------------------------------------------------------
const data = Buffer.alloc(N * 4);
let ditherSeed = 12345;
const drand = () => {
  ditherSeed = (ditherSeed * 1664525 + 1013904223) >>> 0;
  return ditherSeed / 4294967296 - 0.5;
};
for (let i = 0; i < N; i++) {
  const l = clamp(mixL[i] + drand() / 32768, -1, 1);
  const r = clamp(mixR[i] + drand() / 32768, -1, 1);
  data.writeInt16LE(Math.round(l * 32767), i * 4);
  data.writeInt16LE(Math.round(r * 32767), i * 4 + 2);
}
const header = Buffer.alloc(44);
header.write('RIFF', 0);
header.writeUInt32LE(36 + data.length, 4);
header.write('WAVE', 8);
header.write('fmt ', 12);
header.writeUInt32LE(16, 16);
header.writeUInt16LE(1, 20);
header.writeUInt16LE(2, 22);
header.writeUInt32LE(SR, 24);
header.writeUInt32LE(SR * 4, 28);
header.writeUInt16LE(4, 32);
header.writeUInt16LE(16, 34);
header.write('data', 36);
header.writeUInt32LE(data.length, 40);
const outPath = path.resolve(outFile);
fs.mkdirSync(path.dirname(outPath), {recursive: true});
fs.writeFileSync(outPath, Buffer.concat([header, data]));
console.log(`wrote ${outFile} (${(data.length / 1024 / 1024).toFixed(1)} MB)`);
