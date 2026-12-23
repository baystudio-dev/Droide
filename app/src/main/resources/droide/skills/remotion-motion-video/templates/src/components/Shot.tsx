import React from 'react';
import {AbsoluteFill, Easing, interpolate, useCurrentFrame} from 'remotion';

/**
 * Wrap every scene: it lands with a short push-in (settles from `inZoom` to 1 in 8 frames)
 * and leaves with a small push (last 5 frames). Hard cuts on the beat then feel like camera
 * moves instead of slideshow jumps. Keep blur tiny; heavy blur reads as a mistake.
 */
export const Shot: React.FC<{dur: number; children: React.ReactNode; inZoom?: number; outZoom?: number; inFrames?: number; blur?: number}> = ({
  dur,
  children,
  inZoom = 1.08,
  outZoom = 1.04,
  inFrames = 8,
  blur = 4,
}) => {
  const f = useCurrentFrame();
  const inP = interpolate(f, [0, inFrames], [0, 1], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp', easing: Easing.out(Easing.cubic)});
  const outP = interpolate(f, [dur - 5, dur], [0, 1], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp', easing: Easing.in(Easing.cubic)});
  const sc = (inZoom + (1 - inZoom) * inP) * (1 + (outZoom - 1) * outP);
  const b = (1 - inP) * blur + outP * blur * 0.6;
  return <AbsoluteFill style={{transform: `scale(${sc})`, filter: b > 0.3 ? `blur(${b}px)` : undefined, overflow: 'hidden'}}>{children}</AbsoluteFill>;
};
