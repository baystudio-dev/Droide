import React from 'react';
import {AbsoluteFill, Img, OffthreadVideo} from 'remotion';
import type {Cam} from '../lib/motion';

/**
 * Phone frame showing REAL app UI: a screenshot (`img`), a screen recording (`video`)
 * or live React UI (`children`, e.g. <CodeEditor/>). Screen size defaults to 1080x2400.
 * The camera places screen point (cam.x, cam.y) at canvas point (atX, atY).
 */
export const Device: React.FC<{
  cam: Cam;
  atX?: number;
  atY?: number;
  screenW?: number;
  screenH?: number;
  img?: string;
  video?: string;
  trimBefore?: number;
  punch?: number;
  children?: React.ReactNode;
}> = ({cam, atX = 540, atY = 960, screenW = 1080, screenH = 2400, img, video, trimBefore = 0, punch = 0, children}) => {
  const B = Math.round(screenW * 0.028);
  const s = cam.s * (1 + punch);
  return (
    <AbsoluteFill style={{perspective: 2600}}>
      <div
        style={{
          position: 'absolute',
          left: atX - (B + cam.x),
          top: atY - (B + cam.y),
          width: screenW + B * 2,
          height: screenH + B * 2,
          transformOrigin: `${B + cam.x}px ${B + cam.y}px`,
          transform: `scale(${s}) rotateX(${cam.rx}deg) rotateY(${cam.ry}deg) rotateZ(${cam.rz}deg)`,
          borderRadius: screenW * 0.11,
          background: '#0E1014',
          boxShadow: '0 60px 120px rgba(0,0,0,0.55), inset 0 0 0 4px #2A2E37',
        }}
      >
        <div style={{position: 'absolute', left: B, top: B, width: screenW, height: screenH, borderRadius: screenW * 0.085, overflow: 'hidden', background: '#000'}}>
          {img ? <Img src={img} style={{width: screenW, height: screenH, objectFit: 'cover'}} /> : null}
          {video ? <OffthreadVideo src={video} trimBefore={trimBefore} muted style={{width: screenW, height: screenH, objectFit: 'cover'}} /> : null}
          {children}
        </div>
      </div>
    </AbsoluteFill>
  );
};
