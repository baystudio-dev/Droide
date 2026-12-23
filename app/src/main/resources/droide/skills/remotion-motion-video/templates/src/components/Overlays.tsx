import React from 'react';
import {AbsoluteFill, interpolate, useCurrentFrame, useVideoConfig} from 'remotion';
import {OUT} from '../lib/motion';
import {safeArea} from '../lib/safe-area';
import {COLOR} from '../lib/theme';

/** Film grain from SVG noise (no image asset). Seed changes per frame, deterministically. */
export const Grain: React.FC<{opacity?: number}> = ({opacity = 0.06}) => {
  const frame = useCurrentFrame();
  const {width, height} = useVideoConfig();
  const id = `grain-${frame % 12}`;
  return (
    <AbsoluteFill style={{pointerEvents: 'none', mixBlendMode: 'overlay', opacity}}>
      <svg width={width} height={height}>
        <filter id={id}>
          <feTurbulence type="fractalNoise" baseFrequency="0.85" numOctaves="2" seed={frame % 12} stitchTiles="stitch" />
          <feColorMatrix type="saturate" values="0" />
        </filter>
        <rect width="100%" height="100%" filter={`url(#${id})`} />
      </svg>
    </AbsoluteFill>
  );
};

/** Soft dark edges; keeps eyes on the centre. */
export const Vignette: React.FC<{strength?: number}> = ({strength = 0.55}) => (
  <AbsoluteFill style={{pointerEvents: 'none', background: `radial-gradient(ellipse 75% 60% at 50% 46%, rgba(0,0,0,0) 55%, rgba(0,0,0,${strength}) 100%)`}} />
);

/** Short flash at hard section changes (max opacity 0.5 — a full white frame looks like a glitch). */
export const Flash: React.FC<{at: number[]; color?: string; peak?: number; len?: number}> = ({at, color = '#FFFFFF', peak = 0.5, len = 6}) => {
  const frame = useCurrentFrame();
  let o = 0;
  for (const a of at) if (frame >= a && frame < a + len) o = Math.max(o, interpolate(frame - a, [0, len], [peak, 0], {easing: OUT}));
  return o > 0 ? <AbsoluteFill style={{background: color, opacity: o, pointerEvents: 'none'}} /> : null;
};

/** Plain designed background: ink, faint grid, tiny accent light. No random "AI glow blobs". */
export const Backdrop: React.FC<{color?: string; grid?: boolean; accent?: string}> = ({color = COLOR.ink, grid = true, accent = COLOR.accent}) => {
  const frame = useCurrentFrame();
  const {width, height} = useVideoConfig();
  const drift = (frame * 0.4) % 90;
  return (
    <AbsoluteFill style={{background: color}}>
      {grid ? (
        <AbsoluteFill
          style={{
            backgroundImage: 'linear-gradient(rgba(255,255,255,0.045) 2px, transparent 2px), linear-gradient(90deg, rgba(255,255,255,0.045) 2px, transparent 2px)',
            backgroundSize: '90px 90px',
            backgroundPosition: `0 ${drift}px`,
            maskImage: 'radial-gradient(ellipse 80% 70% at 50% 40%, #000 30%, transparent 85%)',
            WebkitMaskImage: 'radial-gradient(ellipse 80% 70% at 50% 40%, #000 30%, transparent 85%)',
          }}
        />
      ) : null}
      <AbsoluteFill style={{background: `radial-gradient(${width * 0.9}px ${height * 0.35}px at 50% 0%, ${accent}22, transparent 70%)`}} />
    </AbsoluteFill>
  );
};

/**
 * Developer overlay: shows where the app UI of TikTok/Reels will cover the video.
 * Turn on with the `showGuides` prop while laying out; always off for the final render.
 */
export const SafeAreaGuide: React.FC = () => {
  const {width, height} = useVideoConfig();
  const s = safeArea(width, height);
  const zone = (st: React.CSSProperties, label: string) => (
    <div style={{position: 'absolute', background: 'rgba(255,40,80,0.22)', border: '3px dashed rgba(255,80,120,0.9)', color: '#fff', fontFamily: 'monospace', fontSize: 26, padding: 8, ...st}}>{label}</div>
  );
  return (
    <AbsoluteFill style={{pointerEvents: 'none'}}>
      {zone({left: 0, right: 0, top: 0, height: s.top}, 'UI atas')}
      {zone({left: 0, right: 0, bottom: 0, height: s.bottom}, 'caption + tombol bawah')}
      {zone({right: 0, top: s.top, bottom: s.bottom, width: s.right}, 'like/share')}
      <div style={{position: 'absolute', left: s.left, top: s.top, right: s.right, bottom: s.bottom, border: '3px solid rgba(80,255,160,0.9)'}} />
    </AbsoluteFill>
  );
};
