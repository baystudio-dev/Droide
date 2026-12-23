import React from 'react';
import {useCurrentFrame, useVideoConfig} from 'remotion';
import {fitText} from '@remotion/layout-utils';
import {useFontsReady} from '../lib/fonts';
import {balance, currentLine, type Lyrics} from '../lib/lyrics';
import {SPRING} from '../lib/motion';
import {COLOR, FONT} from '../lib/theme';
import {spring} from 'remotion';

/**
 * Big lyric caption (karaoke style): words pop in at their sung time, the sung word is
 * the accent colour, the line wraps to ≤2 balanced rows and is sized to always fit the
 * width — no clipped words. Place it inside the safe area.
 */
export const LyricCaption: React.FC<{
  lyrics: Lyrics;
  width: number;
  maxSize?: number;
  color?: string;
  accent?: string;
  font?: string;
  weight?: number;
  /** Seconds the caption appears before the first word (keep 0–0.1). */
  lead?: number;
  uppercase?: boolean;
  align?: 'left' | 'center';
}> = ({lyrics, width, maxSize = 120, color = COLOR.white, accent = COLOR.accent, font = FONT.display, weight = 900, lead = 0.04, uppercase = false, align = 'center'}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const ok = useFontsReady();
  const t = frame / fps;
  const idx = currentLine(lyrics, t + lead);
  if (idx < 0) return null;
  const line = lyrics.lines[idx];
  if (t > line.end + 0.25) return null;
  const rows = balance(uppercase ? line.text.toUpperCase() : line.text, 2, 16);
  const size = Math.min(
    maxSize,
    ...rows.map((r) => (ok ? fitText({text: r, withinWidth: width, fontFamily: font, fontWeight: weight}).fontSize * 0.95 : maxSize)),
  );
  const outP = Math.min(1, Math.max(0, (t - line.end) / 0.25));
  let wi = 0;
  return (
    <div style={{width, textAlign: align, opacity: 1 - outP, transform: `translateY(${-outP * 30}px)`}}>
      {rows.map((r, ri) => (
        <div key={ri} style={{fontFamily: font, fontWeight: weight, fontSize: size, lineHeight: 1.06, whiteSpace: 'pre', letterSpacing: -size * 0.02}}>
          {r.split(' ').map((w, k) => {
            const word = line.words[wi++];
            const wt = word ? word.t : line.start;
            const nextT = line.words[wi]?.t ?? line.end;
            const sp = spring({frame: frame - Math.round((wt - lead) * fps), fps, config: SPRING.bouncy});
            const visible = t + lead >= wt;
            const singing = t >= wt && t < nextT;
            return (
              <span key={k}>
                {k ? ' ' : ''}
                <span style={{display: 'inline-block', color: singing ? accent : color, opacity: visible ? 1 : 0.18, transform: `translateY(${visible ? (1 - sp) * 18 : 0}px) scale(${visible ? 0.9 + 0.1 * sp : 1})`}}>{w}</span>
              </span>
            );
          })}
        </div>
      ))}
    </div>
  );
};

/** Voice-over subtitles from [{start,end,text}] — 1–2 lines, bottom of the safe area. */
export const Subtitles: React.FC<{cues: {start: number; end: number; text: string}[]; width: number; size?: number}> = ({cues, width, size = 50}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const t = frame / fps;
  const cue = cues.find((c) => t >= c.start && t < c.end);
  if (!cue) return null;
  const age = frame - Math.round(cue.start * fps);
  return (
    <div style={{width, display: 'flex', justifyContent: 'center'}}>
      <div style={{maxWidth: width, background: 'rgba(0,0,0,0.62)', color: '#fff', fontFamily: FONT.ui, fontWeight: 800, fontSize: size, lineHeight: 1.25, padding: '14px 26px', borderRadius: 18, textAlign: 'center', opacity: Math.min(1, age / 3)}}>{cue.text}</div>
    </div>
  );
};
