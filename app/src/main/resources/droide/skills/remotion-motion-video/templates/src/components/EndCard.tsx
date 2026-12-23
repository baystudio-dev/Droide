import React from 'react';
import {AbsoluteFill, Img, interpolate, useCurrentFrame, useVideoConfig} from 'remotion';
import {springAt, tween} from '../lib/motion';
import {safeRect} from '../lib/safe-area';
import {COLOR, FONT} from '../lib/theme';

/**
 * End card: mark/logo, name, one-line promise, one call to action. No URLs on screen
 * (people can't tap them and they look like spam); say where to find it instead
 * ("Cari di F-Droid", "Link di bio"). Fades out over the last `fadeOut` frames.
 */
export const EndCard: React.FC<{
  name: string;
  tagline?: string;
  cta?: string;
  logoSrc?: string;
  accent?: string;
  fadeOut?: number;
  durationInFrames: number;
}> = ({name, tagline, cta, logoSrc, accent = COLOR.accent, fadeOut = 12, durationInFrames}) => {
  const frame = useCurrentFrame();
  const {fps, width, height} = useVideoConfig();
  const r = safeRect(width, height);
  // springs start 3 frames 'before' the card so its first frame is never empty/black
  const a = springAt(frame, fps, 'bouncy', -3);
  const b = springAt(frame, fps, 'snappy', 3);
  const drift = 1 + 0.035 * (frame / durationInFrames); // never a frozen frame
  const c = springAt(frame, fps, 'snappy', 11);
  const d = springAt(frame, fps, 'bouncy', 18);
  const fade = tween(frame, durationInFrames - fadeOut, durationInFrames, 1, 0);
  const shine = interpolate(frame, [20, 44], [-30, 130], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'});
  return (
    <AbsoluteFill style={{background: COLOR.ink, opacity: fade}}>
      <div style={{position: 'absolute', left: r.x, width: r.w, top: r.y, height: r.h, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 34, transform: `scale(${drift})`}}>
        <div style={{width: 220, height: 220, borderRadius: 56, background: logoSrc ? 'transparent' : accent, transform: `scale(${a})`, display: 'flex', alignItems: 'center', justifyContent: 'center', overflow: 'hidden', position: 'relative'}}>
          {logoSrc ? <Img src={logoSrc} style={{width: '100%', height: '100%', objectFit: 'contain'}} /> : <span style={{fontFamily: FONT.display, fontWeight: 900, fontSize: 120, color: '#fff'}}>{name.slice(0, 1)}</span>}
          <div style={{position: 'absolute', inset: 0, background: `linear-gradient(105deg, transparent ${shine - 20}%, rgba(255,255,255,0.45) ${shine}%, transparent ${shine + 20}%)`}} />
        </div>
        <div style={{overflow: 'hidden'}}>
          <div style={{fontFamily: FONT.display, fontWeight: 900, fontSize: 132, letterSpacing: -4, color: COLOR.white, transform: `translateY(${(1 - b) * 105}%)`}}>{name}</div>
        </div>
        {tagline ? (
          <div style={{overflow: 'hidden', maxWidth: r.w}}>
            <div style={{fontFamily: FONT.ui, fontWeight: 600, fontSize: 46, color: COLOR.muted, textAlign: 'center', transform: `translateY(${(1 - c) * 105}%)`}}>{tagline}</div>
          </div>
        ) : null}
        {cta ? (
          <div style={{marginTop: 30, background: accent, color: '#fff', fontFamily: FONT.ui, fontWeight: 800, fontSize: 44, padding: '22px 46px', borderRadius: 999, transform: `scale(${0.7 + 0.3 * d})`, opacity: Math.min(1, d * 2)}}>{cta}</div>
        ) : null}
      </div>
    </AbsoluteFill>
  );
};
