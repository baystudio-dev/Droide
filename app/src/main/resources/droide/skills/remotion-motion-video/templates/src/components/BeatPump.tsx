import React from 'react';
import {AbsoluteFill, useCurrentFrame, useVideoConfig} from 'remotion';
import {springImpulse} from '../lib/motion';

/**
 * Beat-synced bounce for any layer: each hit (seconds) gives a springy push in scale,
 * optional rotation and vertical nudge. Smooth on purpose:
 *  - no instant jumps (the spring starts at 0 on the hit), so frames never smear
 *  - no random shake, no RGB split
 * Typical: scale 0.025–0.05 on kicks, rot 0.6–1.2° alternating, y 6–14 px.
 */
export const BeatPump: React.FC<{
  hits: number[];
  strengths?: number[];
  scale?: number;
  rot?: number;
  y?: number;
  freq?: number;
  damping?: number;
  /** Alternate rotation direction every hit (left/right sway). */
  alternate?: boolean;
  children: React.ReactNode;
  style?: React.CSSProperties;
}> = ({hits, strengths, scale = 0.035, rot = 0, y = 0, freq = 3.2, damping = 0.45, alternate = true, children, style}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const t = frame / fps;
  const k = springImpulse(t, hits, {freq, damping, strengths});
  let sign = 1;
  if (alternate && rot) {
    const n = hits.filter((h) => h <= t).length;
    sign = n % 2 === 0 ? 1 : -1;
  }
  return (
    <AbsoluteFill style={{transform: `translateY(${k * y}px) scale(${1 + k * scale}) rotate(${sign * k * rot}deg)`, ...style}}>{children}</AbsoluteFill>
  );
};
