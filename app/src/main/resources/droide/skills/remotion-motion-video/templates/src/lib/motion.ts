import {Easing, interpolate, spring} from 'remotion';

/** House easings. EASE for camera moves, OUT for entrances, IN for exits. */
export const EASE = Easing.bezier(0.65, 0, 0.35, 1);
export const OUT = Easing.out(Easing.cubic);
export const OUT_EXPO = Easing.out(Easing.exp);
export const IN = Easing.in(Easing.cubic);

/** Spring presets (Remotion spring config). */
export const SPRING = {
  /** Text reveals, UI entrances. No visible overshoot. */
  snappy: {damping: 18, stiffness: 190, mass: 0.7},
  /** Stickers, pops, slams. Small overshoot. */
  bouncy: {damping: 11, stiffness: 260, mass: 0.6},
  /** Big objects, camera settles. */
  soft: {damping: 26, stiffness: 110, mass: 1},
} as const;

export const springAt = (frame: number, fps: number, preset: keyof typeof SPRING = 'snappy', delay = 0) =>
  spring({frame: frame - delay, fps, config: SPRING[preset]});

/** Clamped interpolate with an easing — the 90 % case. */
export const tween = (frame: number, from: number, to: number, a: number, b: number, easing = EASE) =>
  interpolate(frame, [from, to], [a, b], {easing, extrapolateLeft: 'clamp', extrapolateRight: 'clamp'});

/**
 * Springy response to a list of hit times (s): each hit kicks a damped oscillator.
 * Starts at 0 on the hit and rises smoothly (no instant jump → no smeared frames),
 * peaks after ~1/(4·freq) s, then settles with a small bounce.
 * Returns roughly −0.3..1 per hit of strength 1 (hits add up, clamp yourself if needed).
 */
export const springImpulse = (
  t: number,
  hits: number[],
  {freq = 3.2, damping = 0.45, strengths}: {freq?: number; damping?: number; strengths?: number[]} = {},
) => {
  const w = 2 * Math.PI * freq;
  const wd = w * Math.sqrt(1 - damping * damping);
  // normalise so a single hit peaks at ~1
  const tPeak = Math.atan(wd / (damping * w)) / wd;
  const norm = 1 / (Math.exp(-damping * w * tPeak) * Math.sin(wd * tPeak));
  let x = 0;
  // only hits in the last 2 s matter
  for (let i = hits.length - 1; i >= 0; i--) {
    const dt = t - hits[i];
    if (dt < 0) continue;
    if (dt > 2) break;
    x += (strengths?.[i] ?? 1) * norm * Math.exp(-damping * w * dt) * Math.sin(wd * dt);
  }
  return x;
};

export type CamKey = {s?: number; x?: number; y?: number; rx?: number; ry?: number; rz?: number};
export type Cam = Required<CamKey>;
const CAM0: Cam = {s: 1, x: 0, y: 0, rx: 0, ry: 0, rz: 0};

/** Eased camera between keyframes [frame, cam]. Missing fields carry the previous key's value. */
export const camAt = (frame: number, keys: [number, CamKey][], easing = EASE): Cam => {
  const filled: [number, Cam][] = [];
  let prev = CAM0;
  for (const [f, k] of keys) {
    prev = {...prev, ...k};
    filled.push([f, prev]);
  }
  if (filled.length === 1) return filled[0][1];
  const fs = filled.map((k) => k[0]);
  const pick = (get: (c: Cam) => number) =>
    interpolate(frame, fs, filled.map((k) => get(k[1])), {easing, extrapolateLeft: 'clamp', extrapolateRight: 'clamp'});
  return {s: pick((c) => c.s), x: pick((c) => c.x), y: pick((c) => c.y), rx: pick((c) => c.rx), ry: pick((c) => c.ry), rz: pick((c) => c.rz)};
};

/**
 * Smoothly follow a moving target (e.g. a typing cursor) with a critically-damped spring.
 * Simulated from frame 0 every call, so any frame renders the same value in any order.
 * Cheap: a few thousand steps of arithmetic.
 */
export const follow = (frame: number, target: (f: number) => number, {fps, halfLife = 0.18, substeps = 4}: {fps: number; halfLife?: number; substeps?: number}) => {
  const omega = 1.678 / Math.max(halfLife, 1e-3); // critically damped: half way to a step in `halfLife` s
  const dt = 1 / fps / substeps;
  let x = target(0);
  let v = 0;
  for (let f = 0; f < frame; f++) {
    const g = target(f + 1);
    for (let s = 0; s < substeps; s++) {
      const a = omega * omega * (g - x) - 2 * omega * v;
      v += a * dt;
      x += v * dt;
    }
  }
  return x;
};

/** Deterministic pseudo random 0..1 from a seed (string or number). Same as remotion's random(). */
export const hash01 = (seed: number | string) => {
  const s = String(seed);
  let h = 2166136261;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  h ^= h >>> 13;
  h = Math.imul(h, 0x5bd1e995);
  h ^= h >>> 15;
  return (h >>> 0) / 4294967296;
};
