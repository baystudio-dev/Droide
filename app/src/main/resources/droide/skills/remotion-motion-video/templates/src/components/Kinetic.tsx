import React from 'react';
import {interpolate, useCurrentFrame, useVideoConfig} from 'remotion';
import {fitText} from '@remotion/layout-utils';
import {springAt, SPRING, OUT, tween} from '../lib/motion';
import {useFontsReady} from '../lib/fonts';
import {COLOR, FONT} from '../lib/theme';
import {spring} from 'remotion';

/** Split "plain *accent* plain" into parts. Accent parts are drawn in the accent colour. */
const parts = (s: string) => s.split(/(\*[^*]+\*)/).filter(Boolean).map((p) => (p.startsWith('*') ? {t: p.slice(1, -1), a: true} : {t: p, a: false}));

/**
 * Headline that reveals from a mask, line by line or word by word (springs, no overshoot).
 * Use *stars* to colour a word with the accent. Text never fades in from nothing at full
 * size; it rises from behind a clip edge, which reads as "designed" instead of "PowerPoint".
 */
export const KineticText: React.FC<{
  lines: string[];
  size?: number;
  mode?: 'line' | 'word';
  delay?: number;
  stagger?: number;
  color?: string;
  accent?: string;
  font?: string;
  weight?: number;
  align?: 'left' | 'center';
  lineHeight?: number;
  exitAt?: number; // local frame when the text leaves (rises out)
  style?: React.CSSProperties;
}> = ({lines, size = 120, mode = 'word', delay = 0, stagger = 3, color = COLOR.white, accent = COLOR.accent, font = FONT.display, weight = 900, align = 'left', lineHeight = 1.0, exitAt, style}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  let idx = 0;
  const out = exitAt === undefined ? 0 : tween(frame, exitAt, exitAt + 8, 0, 1, OUT);
  return (
    <div style={{textAlign: align, ...style}}>
      {lines.map((line, li) => (
        <div key={li} style={{overflow: 'hidden', paddingBottom: size * 0.1, marginBottom: -size * 0.06}}>
          <div
            style={{
              fontFamily: font,
              fontWeight: weight,
              fontSize: size,
              lineHeight,
              letterSpacing: -size * 0.035,
              color,
              whiteSpace: 'pre',
              transform: `translateY(${-out * 110}%)`,
            }}
          >
            {mode === 'line'
              ? (() => {
                  const sp = springAt(frame, fps, 'snappy', delay + li * stagger);
                  return (
                    <span style={{display: 'inline-block', transform: `translateY(${(1 - sp) * 105}%)`}}>
                      {parts(line).map((p, j) => (
                        <span key={j} style={{color: p.a ? accent : undefined}}>
                          {p.t}
                        </span>
                      ))}
                    </span>
                  );
                })()
              : parts(line).flatMap((p, j) =>
                  p.t.split(/(\s+)/).map((w, k) => {
                    if (/^\s+$/.test(w) || w === '') return <span key={`${j}-${k}`}>{w}</span>;
                    const sp = springAt(frame, fps, 'snappy', delay + idx++ * stagger);
                    return (
                      <span key={`${j}-${k}`} style={{display: 'inline-block', color: p.a ? accent : undefined, transform: `translateY(${(1 - sp) * 105}%)`}}>
                        {w}
                      </span>
                    );
                  }),
                )}
          </div>
        </div>
      ))}
    </div>
  );
};

/** One word slammed on a beat: scales down from 1.35 with a bouncy spring. */
export const PopWord: React.FC<{text: string; at?: number; size?: number; color?: string; font?: string; style?: React.CSSProperties}> = ({
  text,
  at = 0,
  size = 220,
  color = COLOR.white,
  font = FONT.impact,
  style,
}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  if (frame < at) return null;
  const sp = spring({frame: frame - at, fps, config: SPRING.bouncy});
  return (
    <div
      style={{
        fontFamily: font,
        fontSize: size,
        lineHeight: 0.92,
        letterSpacing: -size * 0.02,
        color,
        whiteSpace: 'pre',
        transform: `scale(${1.35 - 0.35 * sp})`,
        opacity: Math.min(1, (frame - at + 1) / 2),
        ...style,
      }}
    >
      {text}
    </div>
  );
};

/** Label on a colour block that wipes in from the left (good for keywords and prices). */
export const Sticker: React.FC<{text: string; delay?: number; size?: number; bg?: string; color?: string; rot?: number; style?: React.CSSProperties}> = ({
  text,
  delay = 0,
  size = 96,
  bg = COLOR.accent,
  color = COLOR.white,
  rot = -2,
  style,
}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const wipe = tween(frame, delay, delay + 9, 0, 1);
  const t = springAt(frame, fps, 'snappy', delay + 4);
  return (
    <div style={{position: 'relative', display: 'inline-block', transform: `rotate(${rot}deg)`, ...style}}>
      <div style={{position: 'absolute', inset: 0, background: bg, borderRadius: size * 0.1, transformOrigin: 'left center', transform: `scaleX(${wipe})`}} />
      <div style={{position: 'relative', overflow: 'hidden', padding: `${size * 0.06}px ${size * 0.2}px ${size * 0.12}px`}}>
        <div style={{fontFamily: FONT.display, fontWeight: 900, fontSize: size, lineHeight: 1, letterSpacing: -size * 0.03, color, whiteSpace: 'pre', transform: `translateY(${(1 - t) * 110}%)`}}>{text}</div>
      </div>
    </div>
  );
};

/** Number that counts up with an ease-out, tabular digits so it doesn't wobble. */
export const Counter: React.FC<{from?: number; to: number; start?: number; dur?: number; size?: number; suffix?: string; prefix?: string; decimals?: number; color?: string; locale?: string}> = ({
  from = 0,
  to,
  start = 0,
  dur = 30,
  size = 240,
  suffix = '',
  prefix = '',
  decimals = 0,
  color = COLOR.white,
  locale = 'id-ID',
}) => {
  const frame = useCurrentFrame();
  const v = interpolate(frame, [start, start + dur], [from, to], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp', easing: OUT});
  const txt = v.toLocaleString(locale, {minimumFractionDigits: decimals, maximumFractionDigits: decimals});
  return (
    <div style={{fontFamily: FONT.impact, fontSize: size, lineHeight: 1, color, fontVariantNumeric: 'tabular-nums', whiteSpace: 'pre'}}>
      {prefix}
      {txt}
      {suffix}
    </div>
  );
};

/**
 * A single line that is guaranteed to fit `width` (font size shrinks, never clips).
 * Measures with the real font after it has loaded.
 */
export const FitLine: React.FC<{text: string; width: number; max?: number; min?: number; font?: string; weight?: number; color?: string; style?: React.CSSProperties; children?: React.ReactNode}> = ({
  text,
  width,
  max = 160,
  min = 28,
  font = FONT.display,
  weight = 900,
  color = COLOR.white,
  style,
  children,
}) => {
  const ok = useFontsReady();
  const fit = ok ? fitText({text, withinWidth: width, fontFamily: font, fontWeight: weight}).fontSize : max;
  const size = Math.max(min, Math.min(max, fit * 0.97));
  return (
    <div style={{fontFamily: font, fontWeight: weight, fontSize: size, color, whiteSpace: 'pre', lineHeight: 1.05, ...style}}>{children ?? text}</div>
  );
};
