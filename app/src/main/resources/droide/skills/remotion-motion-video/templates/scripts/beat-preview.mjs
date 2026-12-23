#!/usr/bin/env node
// beat-preview.mjs — audio + click on every beat (accent on downbeats), to CHECK a beat map by ear.
//
//   node scripts/beat-preview.mjs public/audio/music.wav src/data/beats.json out/beat-check.wav [--grid]
//
// --grid uses the fixed grid (bpm/offset) instead of the tracked beats.
// Listen: clicks must sit exactly on the kick/snare. If they drift late/early, fix the map
// (offset, or use the other mode) before animating anything to it.
import {execFileSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const [, , audio, beatsPath, out = 'out/beat-check.wav', flag] = process.argv;
if (!audio || !beatsPath) {
  console.error('usage: node scripts/beat-preview.mjs <audio> <beats.json> [out.wav] [--grid]');
  process.exit(2);
}
const map = JSON.parse(fs.readFileSync(beatsPath, 'utf8'));
const SR = 48000;
const raw = execFileSync('ffmpeg', ['-v', 'error', '-i', audio, '-ac', '2', '-ar', String(SR), '-f', 'f32le', '-'], {maxBuffer: 1 << 30});
const x = new Float32Array(raw.buffer, raw.byteOffset, raw.byteLength / 4);
const n = x.length / 2;
let beats = map.beats;
if (flag === '--grid' && map.grid) {
  beats = [];
  for (let t = map.grid.offset; t < n / SR; t += 60 / map.grid.bpm) beats.push(t);
}
const down = new Set(map.downbeats ?? []);
const y = new Float32Array(x.length);
for (let i = 0; i < x.length; i++) y[i] = x[i] * 0.6;
beats.forEach((t, i) => {
  const f = down.has(i) ? 2000 : 1200;
  const s0 = Math.round(t * SR);
  for (let k = 0; k < SR * 0.03 && s0 + k < n; k++) {
    const v = 0.5 * Math.sin((2 * Math.PI * f * k) / SR) * Math.exp(-k / (SR * 0.006));
    y[(s0 + k) * 2] += v;
    y[(s0 + k) * 2 + 1] += v;
  }
});
const buf = Buffer.alloc(44 + n * 4);
buf.write('RIFF', 0); buf.writeUInt32LE(36 + n * 4, 4); buf.write('WAVEfmt ', 8);
buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(2, 22);
buf.writeUInt32LE(SR, 24); buf.writeUInt32LE(SR * 4, 28); buf.writeUInt16LE(4, 32); buf.writeUInt16LE(16, 34);
buf.write('data', 36); buf.writeUInt32LE(n * 4, 40);
for (let i = 0; i < n * 2; i++) buf.writeInt16LE(Math.round(Math.max(-1, Math.min(1, y[i])) * 32767), 44 + i * 2);
fs.mkdirSync(path.dirname(out), {recursive: true});
fs.writeFileSync(out, buf);
console.log(`${beats.length} clicks → ${out}`);
