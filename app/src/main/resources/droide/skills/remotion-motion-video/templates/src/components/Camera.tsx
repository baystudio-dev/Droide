import React from 'react';
import {AbsoluteFill, useVideoConfig} from 'remotion';

/**
 * Close, tilted "phone POV" camera over a flat stage (an app screen, a code editor…).
 * The stage point (focusX, focusY) is placed at the canvas anchor with zoom + 3D rotation.
 * Depth of field: a blurred copy sits behind a sharp copy that fades out towards the edges,
 * so only the area around the anchor is crisp — the look of a close macro shot.
 *
 * Approved look for lyric/code videos: zoom 1.6–2.6, rotateX 8–16°, rotateY −10–10°,
 * rotateZ −4–4°, dof 6–10 px. Keep text being read inside the sharp zone.
 */
export const TiltCamera: React.FC<{
  stageW: number;
  stageH: number;
  focusX: number;
  focusY: number;
  zoom?: number;
  rx?: number;
  ry?: number;
  rz?: number;
  /** Canvas point where the focus lands (default: centre, a bit above middle). */
  anchorX?: number;
  anchorY?: number;
  /** Edge blur in px (0 = off). */
  dof?: number;
  /** Radius of the sharp zone as a fraction of the canvas (x, y). */
  sharp?: [number, number];
  perspective?: number;
  background?: string;
  children: React.ReactNode;
}> = ({stageW, stageH, focusX, focusY, zoom = 1, rx = 0, ry = 0, rz = 0, anchorX, anchorY, dof = 0, sharp = [0.62, 0.3], perspective = 2200, background = '#05060A', children}) => {
  const {width, height} = useVideoConfig();
  const ax = anchorX ?? width / 2;
  const ay = anchorY ?? height * 0.46;
  const plane = (
    <AbsoluteFill style={{perspective, perspectiveOrigin: `${ax}px ${ay}px`}}>
      <div
        style={{
          position: 'absolute',
          left: ax - focusX,
          top: ay - focusY,
          width: stageW,
          height: stageH,
          transformOrigin: `${focusX}px ${focusY}px`,
          transform: `scale(${zoom}) rotateX(${rx}deg) rotateY(${ry}deg) rotateZ(${rz}deg)`,
        }}
      >
        {children}
      </div>
    </AbsoluteFill>
  );
  if (dof <= 0.2) return <AbsoluteFill style={{background, overflow: 'hidden'}}>{plane}</AbsoluteFill>;
  const mask = `radial-gradient(ellipse ${width * sharp[0]}px ${height * sharp[1]}px at ${ax}px ${ay}px, #000 55%, transparent 100%)`;
  return (
    <AbsoluteFill style={{background, overflow: 'hidden'}}>
      <AbsoluteFill style={{filter: `blur(${dof}px)`}}>{plane}</AbsoluteFill>
      <AbsoluteFill style={{WebkitMaskImage: mask, maskImage: mask}}>{plane}</AbsoluteFill>
    </AbsoluteFill>
  );
};

/**
 * Pick a zoom so that the text span [x0, x1] (stage px) fits inside `fitWidth` canvas px.
 * Use for lyrics: x0 = start of the lyric words, x1 = cursor. Clamp between min and max.
 */
export const zoomToFit = (x0: number, x1: number, fitWidth: number, min = 1, max = 2.6) => {
  const span = Math.max(1, x1 - x0);
  return Math.max(min, Math.min(max, fitWidth / span));
};
