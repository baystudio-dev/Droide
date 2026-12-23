import {secToFrame} from './timing';

/** lyrics.json shape (made by scripts/lyrics-to-json.mjs). Times in seconds. */
export type LyricWord = {t: number; text: string};
export type LyricLine = {start: number; end: number; text: string; words: LyricWord[]};
export type Lyrics = {lines: LyricLine[]; source?: string; wordTiming?: 'exact' | 'estimated'};

/** Active line index at time t (−1 between lines). */
export const activeLine = (lyrics: Lyrics, t: number) => lyrics.lines.findIndex((l) => t >= l.start && t < l.end);

/** Last line that has started (keeps the previous line on screen in gaps). */
export const currentLine = (lyrics: Lyrics, t: number) => {
  let idx = -1;
  lyrics.lines.forEach((l, i) => {
    if (t >= l.start) idx = i;
  });
  return idx;
};

/** Words of a line that have been sung by time t. */
export const sungWords = (line: LyricLine, t: number) => line.words.filter((w) => w.t <= t).length;

/** Word list in frames — feed to keysFromWords() to type lyrics in sync. */
export const wordFrames = (line: LyricLine, fps: number, lead = 0) => line.words.map((w) => ({f: secToFrame(w.t - lead, fps), text: w.text}));

/**
 * Split a line into at most `maxLines` rows with balanced length, never inside a word.
 * Used before fitText so a long lyric wraps instead of being cut.
 */
export const balance = (text: string, maxLines = 2, maxChars = 18): string[] => {
  const words = text.split(/\s+/).filter(Boolean);
  if (text.length <= maxChars || maxLines < 2 || words.length < 2) return [text];
  let best: string[] = [text];
  let bestScore = Infinity;
  for (let i = 1; i < words.length; i++) {
    const a = words.slice(0, i).join(' ');
    const b = words.slice(i).join(' ');
    const score = Math.max(a.length, b.length);
    if (score < bestScore) {
      bestScore = score;
      best = [a, b];
    }
  }
  return best;
};

/**
 * Break a long line into chunks of whole words (≤ maxChars each, balanced), keeping word times.
 * Typed lyrics should never need a zoom-out so far that text gets small: in a terminal or
 * editor, put each chunk on its own row.
 */
export const chunkWords = (line: LyricLine, maxChars = 22): LyricWord[][] => {
  const total = line.text.length;
  const parts = Math.max(1, Math.ceil(total / maxChars));
  const target = total / parts;
  const out: LyricWord[][] = [[]];
  let len = 0;
  line.words.forEach((w) => {
    const cur = out[out.length - 1];
    if (cur.length && len + w.text.length > target + 3 && out.length < parts) {
      out.push([w]);
      len = w.text.length;
    } else {
      cur.push(w);
      len += (cur.length > 1 ? 1 : 0) + w.text.length;
    }
  });
  return out;
};
