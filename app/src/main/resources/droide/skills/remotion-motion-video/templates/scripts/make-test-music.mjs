#!/usr/bin/env node
// make-test-music.mjs — royalty-free placeholder track for layout/sync tests (no dependencies).
// Drums + bass + pad at an exact BPM, so you can check beat sync before the real song is ready.
//
//   node scripts/make-test-music.mjs public/audio/music.wav --bpm=120 --seconds=20 [--intro-bars=1] [--seed=7]
//
// Output: 48 kHz stereo 16-bit WAV, peak −1 dBFS. Bar 1 = intro (pad + hats only), drums start bar 2.
import fs from 'node:fs';
import path from 'node:path';

const args = Object.fromEntries(process.argv.slice(3).map((a) => a.replace(/^--/, '').split('=')));
const out = process.argv[2] ?? 'public/audio/music.wav';
const BPM = Number(args.bpm ?? 120);
const SECONDS = Number(args.seconds ?? 20);
const INTRO = Number(args['intro-bars'] ?? 1);
let seed = Number(args.seed ?? 7);
const SR = 48000;
const N = Math.round(SR * SECONDS);
const L = new Float32Array(N);
const R = new Float32Array(N);
const beat = 60 / BPM;
const rnd = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296) * 2 - 1;

const add = (t0, fn, len, panL = 1, panR = 1) => {
  const s0 = Math.round(t0 * SR);
  const n = Math.round(len * SR);
  for (let i = 0; i < n && s0 + i < N; i++) {
    if (s0 + i < 0) continue;
    const v = fn(i / SR);
    L[s0 + i] += v * panL;
    R[s0 + i] += v * panR;
  }
};

const kick = (t) => add(t, (x) => {
  const f = 45 + 95 * Math.exp(-x * 28);
  return 0.95 * Math.sin(2 * Math.PI * f * x - 0.0) * Math.exp(-x * 7) + 0.25 * Math.exp(-x * 300) * rnd();
}, 0.45);
const snare = (t) => {
  let lp = 0;
  add(t, (x) => {
    const n = rnd();
    const hp = n - lp;
    lp += 0.25 * (n - lp);
    return 0.42 * hp * Math.exp(-x * 16) + 0.3 * Math.sin(2 * Math.PI * 185 * x) * Math.exp(-x * 25);
  }, 0.3, 0.9, 1);
};
const hat = (t, a) => {
  let prev = 0;
  add(t, (x) => {
    const n = rnd();
    const v = n - prev;
    prev = n;
    return a * v * Math.exp(-x * 70);
  }, 0.08, 1, 0.8);
};
const NOTE = (m) => 440 * Math.pow(2, (m - 69) / 12);
const CHORDS = [[57, 60, 64], [53, 57, 60], [48, 52, 55], [55, 59, 62]]; // Am F C G
const bass = (t, midi, len) => {
  let lp = 0;
  add(t, (x) => {
    const ph = (NOTE(midi) * x) % 1;
    const saw = 2 * ph - 1;
    lp += 0.06 * (saw - lp);
    const env = Math.min(1, x * 200) * Math.exp(-x * 2.5);
    return 0.5 * lp * env;
  }, len);
};
const pad = (t, notes, len) =>
  add(t, (x) => {
    const env = Math.min(1, x / 0.4) * Math.min(1, (len - x) / 0.3);
    let v = 0;
    for (const m of notes) v += Math.sin(2 * Math.PI * NOTE(m) * x) + 0.3 * Math.sin(2 * Math.PI * NOTE(m) * 2.003 * x);
    return 0.05 * v * Math.max(0, env);
  }, len, 0.9, 1);

const bars = Math.ceil(SECONDS / (beat * 4));
const kicks = [];
for (let b = 0; b < bars; b++) {
  const t0 = b * 4 * beat;
  const ch = CHORDS[b % 4];
  pad(t0, ch, beat * 4);
  for (let e = 0; e < 8; e++) hat(t0 + e * beat * 0.5, e % 2 ? 0.16 : 0.09);
  if (b < INTRO) continue;
  for (let q = 0; q < 4; q++) {
    kick(t0 + q * beat);
    kicks.push(t0 + q * beat);
    if (q % 2 === 1) snare(t0 + q * beat);
    bass(t0 + q * beat, ch[0] - 24, beat * 0.45);
    bass(t0 + (q + 0.5) * beat, ch[0] - 12, beat * 0.4);
  }
}
// simple sidechain feel: duck everything a little right after each kick
for (const k of kicks) {
  const s0 = Math.round(k * SR);
  for (let i = 0; i < SR * 0.18 && s0 + i < N; i++) {
    const g = 1 - 0.35 * Math.exp(-i / (SR * 0.06));
    L[s0 + i] *= g;
    R[s0 + i] *= g;
  }
}
// fade out last 1.5 s, soft clip, normalise to −1 dBFS
let peak = 0;
for (let i = 0; i < N; i++) {
  const f = Math.min(1, (N - i) / (SR * 1.5));
  L[i] = Math.tanh(L[i] * 1.2) * f;
  R[i] = Math.tanh(R[i] * 1.2) * f;
  peak = Math.max(peak, Math.abs(L[i]), Math.abs(R[i]));
}
const gain = 0.891 / (peak || 1);
const buf = Buffer.alloc(44 + N * 4);
buf.write('RIFF', 0);
buf.writeUInt32LE(36 + N * 4, 4);
buf.write('WAVEfmt ', 8);
buf.writeUInt32LE(16, 16);
buf.writeUInt16LE(1, 20);
buf.writeUInt16LE(2, 22);
buf.writeUInt32LE(SR, 24);
buf.writeUInt32LE(SR * 4, 28);
buf.writeUInt16LE(4, 32);
buf.writeUInt16LE(16, 34);
buf.write('data', 36);
buf.writeUInt32LE(N * 4, 40);
for (let i = 0; i < N; i++) {
  buf.writeInt16LE(Math.round(Math.max(-1, Math.min(1, L[i] * gain)) * 32767), 44 + i * 4);
  buf.writeInt16LE(Math.round(Math.max(-1, Math.min(1, R[i] * gain)) * 32767), 46 + i * 4);
}
fs.mkdirSync(path.dirname(out), {recursive: true});
fs.writeFileSync(out, buf);
console.log(`wrote ${out}: ${SECONDS}s, ${BPM} BPM, drums from ${(INTRO * 4 * beat).toFixed(3)}s`);
