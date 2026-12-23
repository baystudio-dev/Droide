#!/usr/bin/env node
// lyrics-to-json.mjs — timed lyrics → src/data/lyrics.json (word-level), no dependencies.
//
//   node scripts/lyrics-to-json.mjs <in.lrc|in.srt|in.tsv> <out.json> [--offset=0] [--beats=src/data/beats.json --snap=4]
//
// Inputs:
//   LRC           [00:12.40]baris lirik            (line start; end = next line start)
//   enhanced LRC  [00:12.40]<00:12.40>kata <00:12.71>kata …   (exact word times)
//   SRT           standard blocks (start --> end)
//   TSV           start<TAB>end<TAB>text   (seconds or mm:ss.xx)
// Without word times, words are spread over the line by syllable weight → wordTiming
// "estimated". Check by ear and fix the times that matter (first word of each line!).
// --snap=4 snaps ESTIMATED word times to the nearest 1/4 beat of the beat map.
import fs from 'node:fs';
import path from 'node:path';

const [, , input, output = 'src/data/lyrics.json', ...rest] = process.argv;
if (!input) {
  console.error('usage: node scripts/lyrics-to-json.mjs <lyrics.lrc|.srt|.tsv> <out.json> [--offset=0]');
  process.exit(2);
}
const opt = Object.fromEntries(rest.map((a) => a.replace(/^--/, '').split('=')));
const OFFSET = Number(opt.offset ?? 0);
const src = fs.readFileSync(input, 'utf8').replace(/\r/g, '');

const ts = (s) => {
  const m = String(s).trim().match(/^(?:(\d+):)?(\d+)(?:[.,](\d+))?$/);
  if (!m) return NaN;
  const [, mm, ss, frac] = m;
  return (Number(mm ?? 0) * 60) + Number(ss) + (frac ? Number(`0.${frac}`) : 0);
};
const srtTs = (s) => {
  const m = s.trim().match(/(\d+):(\d+):(\d+)[,.](\d+)/);
  return m ? Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3]) + Number(`0.${m[4]}`) : NaN;
};

/** @type {{start:number,end:number|null,text:string,words:{t:number,text:string}[]|null}[]} */
let lines = [];
if (/-->/.test(src)) {
  for (const block of src.split(/\n\s*\n/)) {
    const rows = block.split('\n').filter(Boolean);
    const i = rows.findIndex((r) => r.includes('-->'));
    if (i < 0) continue;
    const [a, b] = rows[i].split('-->');
    lines.push({start: srtTs(a), end: srtTs(b), text: rows.slice(i + 1).join(' ').replace(/<[^>]+>/g, '').trim(), words: null});
  }
} else if (/^\[\d+:\d+/m.test(src)) {
  for (const row of src.split('\n')) {
    const m = row.match(/^\[(\d+:\d+(?:[.,]\d+)?)\](.*)$/);
    if (!m) continue;
    const body = m[2];
    let words = null;
    if (/<\d+:\d+/.test(body)) {
      words = [...body.matchAll(/<(\d+:\d+(?:[.,]\d+)?)>\s*([^<]*)/g)].map((w) => ({t: ts(w[1]), text: w[2].trim()})).filter((w) => w.text);
    }
    const text = body.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
    lines.push({start: ts(m[1]), end: null, text, words});
  }
} else {
  for (const row of src.split('\n')) {
    const [a, b, ...t] = row.split('\t');
    if (!t.length) continue;
    lines.push({start: ts(a), end: ts(b), text: t.join(' ').trim(), words: null});
  }
}
lines = lines.filter((l) => Number.isFinite(l.start)).sort((a, b) => a.start - b.start);
// empty LRC rows mark the end of the previous line
const out = [];
lines.forEach((l, i) => {
  const next = lines[i + 1];
  if (!l.text) return;
  const end = l.end ?? (next ? next.start - 0.05 : l.start + 4);
  out.push({...l, end});
});

const syll = (w) => Math.max(1, (w.toLowerCase().match(/[aiueoéèy]+/g) ?? []).length);
let estimated = false;
let beats = null;
if (opt.beats) beats = JSON.parse(fs.readFileSync(opt.beats, 'utf8'));
const snap = (t) => {
  if (!beats || !opt.snap) return t;
  const sub = Number(opt.snap);
  const b = beats.beats;
  let i = 0;
  while (i + 1 < b.length && b[i + 1] <= t) i++;
  const len = (b[i + 1] ?? b[i] + 60 / beats.bpm) - b[i];
  const step = len / sub;
  const s = b[i] + Math.round((t - b[i]) / step) * step;
  return Math.abs(s - t) < step * 0.5 ? s : t;
};
const lyrics = out.map((l) => {
  let words = l.words;
  if (!words || !words.length) {
    estimated = true;
    const ws = l.text.split(/\s+/).filter(Boolean);
    const weights = ws.map(syll);
    const total = weights.reduce((a, b) => a + b, 0);
    const span = Math.max(0.3, (l.end - l.start) * 0.85); // leave a little air at the end
    let acc = 0;
    words = ws.map((w, i) => {
      const t = l.start + (span * acc) / total;
      acc += weights[i];
      return {t: i === 0 ? t : snap(t), text: w};
    });
  }
  const sh = (t) => +(t + OFFSET).toFixed(3);
  return {start: sh(l.start), end: sh(l.end), text: l.text, words: words.map((w) => ({t: sh(w.t), text: w.text}))};
});
fs.mkdirSync(path.dirname(output), {recursive: true});
fs.writeFileSync(output, JSON.stringify({source: path.basename(input), wordTiming: estimated ? 'estimated' : 'exact', lines: lyrics}, null, 1));
console.log(`${lyrics.length} lines → ${output}${estimated ? ' (word times ESTIMATED — check by ear)' : ''}`);
