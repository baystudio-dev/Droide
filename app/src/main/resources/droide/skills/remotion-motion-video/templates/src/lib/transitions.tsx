import React from 'react';
import {AbsoluteFill, interpolate} from 'remotion';
import type {TransitionPresentation, TransitionPresentationComponentProps} from '@remotion/transitions';

/**
 * Custom presentations for <TransitionSeries.Transition presentation={…} />.
 * Keep transitions short (6–12 frames at 30 fps) and land the new scene ON a beat.
 */

type ZoomProps = {zoom: number; blur: number};

const ZoomThroughComp: React.FC<TransitionPresentationComponentProps<ZoomProps>> = ({children, presentationDirection, presentationProgress, passedProps}) => {
  const p = presentationProgress;
  const entering = presentationDirection === 'entering';
  // exiting scene pushes in and fades; entering scene settles from slightly larger
  const scale = entering ? interpolate(p, [0, 1], [passedProps.zoom, 1]) : interpolate(p, [0, 1], [1, passedProps.zoom * 1.15]);
  const opacity = entering ? interpolate(p, [0, 0.5, 1], [0, 1, 1]) : interpolate(p, [0, 0.5, 1], [1, 1, 0]);
  const blur = (entering ? 1 - p : p) * passedProps.blur;
  return <AbsoluteFill style={{transform: `scale(${scale})`, opacity, filter: blur > 0.3 ? `blur(${blur}px)` : undefined}}>{children}</AbsoluteFill>;
};

/** Push through into the next scene. Good for "and then…" moments. */
export const zoomThrough = (props: Partial<ZoomProps> = {}): TransitionPresentation<ZoomProps> => ({
  component: ZoomThroughComp,
  props: {zoom: props.zoom ?? 1.25, blur: props.blur ?? 6},
});

type WhipProps = {direction: 'left' | 'right' | 'up' | 'down'; distance: number};

const WhipComp: React.FC<TransitionPresentationComponentProps<WhipProps>> = ({children, presentationDirection, presentationProgress, passedProps}) => {
  const p = presentationProgress;
  const entering = presentationDirection === 'entering';
  const sign = passedProps.direction === 'left' || passedProps.direction === 'up' ? -1 : 1;
  const d = passedProps.distance;
  const off = entering ? (1 - p) * -sign * d : p * sign * d;
  const horiz = passedProps.direction === 'left' || passedProps.direction === 'right';
  const speed = Math.sin(p * Math.PI); // fastest mid-move
  return (
    <AbsoluteFill
      style={{
        transform: horiz ? `translateX(${off}px)` : `translateY(${off}px)`,
        filter: speed > 0.15 ? `blur(${speed * 5}px)` : undefined,
      }}
    >
      {children}
    </AbsoluteFill>
  );
};

/** Fast camera whip between scenes (both scenes move together). */
export const whip = (props: Partial<WhipProps> = {}): TransitionPresentation<WhipProps> => ({
  component: WhipComp,
  props: {direction: props.direction ?? 'left', distance: props.distance ?? 1080},
});
