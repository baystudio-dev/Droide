import React from 'react';
import {AbsoluteFill, Audio, interpolate, Sequence, staticFile, useCurrentFrame, useVideoConfig} from 'remotion';
import {BeatPump} from '../components/BeatPump';
import {Counter, KineticText, PopWord, Sticker} from '../components/Kinetic';
import {Backdrop, Flash, Grain, SafeAreaGuide, Vignette} from '../components/Overlays';
import {Shot} from '../components/Shot';
import {OUT, springAt, tween} from '../lib/motion';
import {safeRect} from '../lib/safe-area';
import {COLOR, FONT} from '../lib/theme';
import {beatFrame, type BeatMap} from '../lib/timing';

/**
 * Pure motion-graphic piece, cut on the beat map:
 * intro line (before the drop) → word slams on every 2nd beat → stat counter with a drawn
 * ring → three-point list → lockup. Every hard change lands on a beat frame.
 */
export type MotionGraphicProps = {
  beats: BeatMap;
  music: string;
  intro: string[];
  slams: string[];
  stat: {to: number; suffix: string; label: string};
  points: string[];
  lockup: {title: string; sub: string};
  accent: string;
  showGuides?: boolean;
};

const Ring: React.FC<{progress: number; size: number; color: string}> = ({progress, size, color}) => {
  const r = size / 2 - 14;
  const c = 2 * Math.PI * r;
  return (
    <svg width={size} height={size} style={{position: 'absolute', transform: 'rotate(-90deg)'}}>
      <circle cx={size / 2} cy={size / 2} r={r} stroke="rgba(255,255,255,0.08)" strokeWidth={14} fill="none" />
      <circle cx={size / 2} cy={size / 2} r={r} stroke={color} strokeWidth={14} fill="none" strokeLinecap="round" strokeDasharray={c} strokeDashoffset={c * (1 - progress)} />
    </svg>
  );
};

export const MotionGraphic: React.FC<MotionGraphicProps> = ({beats, music, intro, slams, stat, points, lockup, accent, showGuides}) => {
  const frame = useCurrentFrame();
  const {fps, width, height, durationInFrames} = useVideoConfig();
  const r = safeRect(width, height);
  const hits = beats.kicks?.length ? beats.kicks : beats.beats;
  // first beat of the drop = first kick; build the timeline from beat numbers after it
  const drop = beats.beats.findIndex((b) => b >= (hits[0] ?? 0) - 0.03);
  const B = (n: number) => beatFrame(beats, drop + n, fps);
  const slamEnd = B(slams.length * 2);
  const statEnd = B(slams.length * 2 + 4);
  const listEnd = B(slams.length * 2 + 4 + points.length * 2);
  const local = (from: number) => hits.map((h) => h - from / fps);

  return (
    <AbsoluteFill style={{background: COLOR.ink}}>
      <Backdrop accent={accent} />
      {/* 1. intro: calm line reveal before the drums */}
      <Sequence durationInFrames={B(0)}>
        <Shot dur={B(0)} inZoom={1.02}>
          <div style={{position: 'absolute', left: r.x, top: r.y + r.h * 0.34, width: r.w}}>
            <KineticText lines={intro} size={120} accent={accent} stagger={5} delay={6} />
          </div>
        </Shot>
      </Sequence>
      {/* 2. slams: one word every 2 beats, alternating colour blocks */}
      {slams.map((w, i) => (
        <Sequence key={w + i} from={B(i * 2)} durationInFrames={B(i * 2 + 2) - B(i * 2)}>
          <BeatPump hits={local(B(i * 2))} scale={0.04} rot={1}>
            <AbsoluteFill style={{background: i % 2 ? accent : 'transparent', display: 'flex', alignItems: 'center', justifyContent: 'center'}}>
              <PopWord text={w} size={Math.min(300, (r.w / Math.max(4, w.length)) * 1.7)} color={COLOR.white} />
            </AbsoluteFill>
          </BeatPump>
        </Sequence>
      ))}
      {/* 3. stat */}
      <Sequence from={slamEnd} durationInFrames={statEnd - slamEnd}>
        <Shot dur={statEnd - slamEnd}>
          <AbsoluteFill style={{display: 'flex', alignItems: 'center', justifyContent: 'center', flexDirection: 'column', gap: 40}}>
            <div style={{position: 'relative', width: 620, height: 620, display: 'flex', alignItems: 'center', justifyContent: 'center'}}>
              <Ring progress={tween(frame - slamEnd, 0, 36, 0, stat.to / 100, OUT)} size={620} color={accent} />
              <Counter to={stat.to} dur={36} suffix={stat.suffix} size={200} />
            </div>
            <div style={{fontFamily: FONT.ui, fontWeight: 600, fontSize: 52, color: COLOR.muted}}>{stat.label}</div>
          </AbsoluteFill>
        </Shot>
      </Sequence>
      {/* 4. three points, each on a downbeat */}
      <Sequence from={statEnd} durationInFrames={listEnd - statEnd}>
        <Shot dur={listEnd - statEnd}>
          <div style={{position: 'absolute', left: r.x, top: r.y + r.h * 0.22, width: r.w, display: 'flex', flexDirection: 'column', gap: 54}}>
            {points.map((pt, i) => {
              const at = B(slams.length * 2 + 4 + i * 2) - statEnd;
              const sp = springAt(frame - statEnd, fps, 'snappy', at);
              return (
                <div key={pt} style={{display: 'flex', alignItems: 'center', gap: 34, opacity: sp, transform: `translateX(${(1 - sp) * -60}px)`}}>
                  <div style={{fontFamily: FONT.mono, fontWeight: 700, fontSize: 40, color: accent}}>{String(i + 1).padStart(2, '0')}</div>
                  <div style={{fontFamily: FONT.display, fontWeight: 800, fontSize: 96, color: COLOR.white, letterSpacing: -2}}>{pt}</div>
                </div>
              );
            })}
          </div>
        </Shot>
      </Sequence>
      {/* 5. lockup */}
      <Sequence from={listEnd}>
        <AbsoluteFill style={{display: 'flex', alignItems: 'center', justifyContent: 'center', flexDirection: 'column', gap: 28, transform: `scale(${1 + 0.0012 * (frame - listEnd)})`, opacity: interpolate(frame, [durationInFrames - 12, durationInFrames], [1, 0], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'})}}>
          <KineticText lines={[lockup.title]} size={170} align="center" mode="line" accent={accent} />
          <Sticker text={lockup.sub} delay={8} size={64} bg={accent} rot={0} />
        </AbsoluteFill>
      </Sequence>
      <Flash at={[B(0), slamEnd, statEnd, listEnd]} peak={0.35} />
      <Vignette strength={0.45} />
      <Grain opacity={0.06} />
      <Audio src={staticFile(music)} />
      {showGuides ? <SafeAreaGuide /> : null}
    </AbsoluteFill>
  );
};
