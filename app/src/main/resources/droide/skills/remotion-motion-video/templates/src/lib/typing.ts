import {hash01} from './motion';

/**
 * Typing model. A script is a list of keyframes [frame, fullTextAtThatFrame].
 * Between two keys the text is edited like a person would: backspace to the common
 * prefix, then type the rest, one character per step, evenly spread.
 * That gives typo fixes for free: [10,'helo'], [16,'hel'], [24,'hello'].
 */
export type TypeKey = [number, string];

const commonPrefix = (a: string, b: string) => {
  let i = 0;
  while (i < a.length && i < b.length && a[i] === b[i]) i++;
  return i;
};

export const typedAt = (frame: number, keys: TypeKey[]): string => {
  if (!keys.length) return '';
  if (frame <= keys[0][0]) return keys[0][1];
  for (let k = 0; k < keys.length - 1; k++) {
    const [f0, a] = keys[k];
    const [f1, b] = keys[k + 1];
    if (frame >= f1) continue;
    const p = commonPrefix(a, b);
    const del = a.length - p;
    const add = b.length - p;
    const steps = del + add;
    if (steps === 0) return a;
    const n = Math.floor(((frame - f0) / Math.max(1, f1 - f0)) * steps);
    if (n < del) return a.slice(0, a.length - n);
    return b.slice(0, p + (n - del));
  }
  return keys[keys.length - 1][1];
};

/** True while characters are changing (cursor stays solid while typing, blinks when idle). */
export const isTyping = (frame: number, keys: TypeKey[]) => {
  for (let k = 0; k < keys.length - 1; k++) {
    if (frame >= keys[k][0] && frame < keys[k + 1][0] && keys[k][1] !== keys[k + 1][1]) return true;
  }
  return false;
};

/** Cursor visibility: solid while typing, 500 ms blink otherwise. */
export const cursorOn = (frame: number, fps: number, keys?: TypeKey[]) =>
  (keys && isTyping(frame, keys)) || Math.floor(frame / (fps * 0.5)) % 2 === 0;

/**
 * Build human-looking keys for typing `text` between two frames.
 * Words get slightly uneven speed (deterministic jitter); spaces are quick.
 */
export const typeKeys = (text: string, start: number, end: number, seed = 1, from = ''): TypeKey[] => {
  const keys: TypeKey[] = [[start, from]];
  const words = text.slice(from.length).split(/(?<= )/);
  const weights = words.map((w, i) => w.length * (0.75 + 0.5 * hash01(`${seed}:${i}`)));
  const total = weights.reduce((a, b) => a + b, 0) || 1;
  let acc = from;
  let t = start;
  words.forEach((w, i) => {
    t += ((end - start) * weights[i]) / total;
    acc += w;
    keys.push([Math.round(t), acc]);
  });
  return keys;
};

/**
 * Keys from timed words (lyrics): each word starts appearing at its own time and is
 * fully typed by `wordFrames` later (or the next word's time, whichever is first),
 * so the screen never runs ahead of or behind the singer.
 */
export const keysFromWords = (words: {f: number; text: string}[], prefix = '', wordFrames = 6): TypeKey[] => {
  const keys: TypeKey[] = [];
  let acc = prefix;
  words.forEach((w, i) => {
    const sep = i === 0 ? '' : ' ';
    const next = words[i + 1]?.f ?? w.f + wordFrames;
    keys.push([w.f, acc]);
    acc = acc + sep + w.text;
    keys.push([Math.min(w.f + wordFrames, Math.max(w.f + 1, next - 1)), acc]);
  });
  return keys;
};
