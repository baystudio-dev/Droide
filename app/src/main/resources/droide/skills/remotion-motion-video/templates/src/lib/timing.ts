/**
 * Timing helpers. Everything is a pure function of time/frame so renders are deterministic.
 * Times in data files are in SECONDS; convert to frames with the composition fps.
 */

export type Envelope = {fps: number; low: number[]; mid: number[]; high: number[]};

export type BeatMap = {
  /** Median tempo of the tracked beats. */
  bpm: number;
  /** Time of the first tracked beat (s). */
  offset: number;
  /** Every tracked beat (s). Follows tempo drift, unlike a fixed grid. */
  beats: number[];
  /** Beat indices that start a bar (guess: strongest low-band phase of 4). */
  downbeats?: number[];
  /** Strong onsets (kicks, snares, hits) with strength 0..1. */
  onsets?: {t: number; s: number}[];
  /** Kick-ish (low band) and snare/hat-ish (high band) hits, s. */
  kicks?: number[];
  snares?: number[];
  /** Band energy per video frame, normalised 0..1. */
  env?: Envelope;
  duration: number;
};

export const secToFrame = (s: number, fps: number) => Math.round(s * fps);
export const frameToSec = (f: number, fps: number) => f / fps;

/** Fixed grid when you only know bpm + offset. */
export const gridBeats = (bpm: number, offset: number, count: number) =>
  Array.from({length: count}, (_, i) => offset + (i * 60) / bpm);

/** Time of beat n. Uses tracked beats when present, extrapolates the grid outside them. */
export const beatTime = (map: BeatMap, n: number): number => {
  const b = map.beats;
  if (b.length && n >= 0 && n < b.length) return b[Math.floor(n)] + (n % 1) * beatLen(map, Math.floor(n));
  const p = 60 / map.bpm;
  if (b.length && n >= b.length) return b[b.length - 1] + (n - (b.length - 1)) * p;
  return map.offset + n * p;
};

/** Length of beat n (s). */
export const beatLen = (map: BeatMap, n: number) => {
  const b = map.beats;
  if (n >= 0 && n + 1 < b.length) return b[n + 1] - b[n];
  return 60 / map.bpm;
};

export const beatFrame = (map: BeatMap, n: number, fps: number) => secToFrame(beatTime(map, n), fps);

/** Index of the last beat at or before t (−1 before the first beat). Binary search. */
export const beatIndexAt = (map: BeatMap, t: number) => lastIndexAtOrBefore(map.beats, t);

/** Position inside the current beat, 0 at the beat, →1 just before the next. */
export const beatPhase = (map: BeatMap, t: number) => {
  const i = beatIndexAt(map, t);
  if (i < 0) return 0;
  return Math.min(1, (t - map.beats[i]) / beatLen(map, i));
};

export const lastIndexAtOrBefore = (sorted: number[], t: number) => {
  let lo = 0;
  let hi = sorted.length - 1;
  let ans = -1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (sorted[mid] <= t) {
      ans = mid;
      lo = mid + 1;
    } else hi = mid - 1;
  }
  return ans;
};

/** Nearest beat time to t, optionally on a subdivision (2 = eighths, 4 = sixteenths). */
export const snapToBeat = (map: BeatMap, t: number, subdivision = 1) => {
  const i = Math.max(0, beatIndexAt(map, t));
  const len = beatLen(map, i) / subdivision;
  const base = beatTime(map, i);
  return base + Math.round((t - base) / len) * len;
};

/** Band envelope value at a frame (linear between samples). */
export const envAt = (map: BeatMap, band: keyof Omit<Envelope, 'fps'>, frame: number, fps: number) => {
  const e = map.env;
  if (!e) return 0;
  const arr = e[band];
  const x = (frame / fps) * e.fps;
  const i = Math.floor(x);
  if (i < 0) return arr[0] ?? 0;
  if (i >= arr.length - 1) return arr[arr.length - 1] ?? 0;
  const f = x - i;
  return arr[i] * (1 - f) + arr[i + 1] * f;
};

/** Beat times inside [from, to) seconds — handy for passing hits to BeatPump. */
export const beatsBetween = (times: number[], from: number, to: number) => times.filter((t) => t >= from && t < to);
