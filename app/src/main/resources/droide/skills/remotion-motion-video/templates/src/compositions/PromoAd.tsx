import React from 'react';
import {AbsoluteFill, Audio, staticFile, useCurrentFrame, useVideoConfig} from 'remotion';
import {linearTiming, springTiming, TransitionSeries} from '@remotion/transitions';
import {fade} from '@remotion/transitions/fade';
import {BeatPump} from '../components/BeatPump';
import {Chat, type ChatMsg} from '../components/Chat';
import {CodeEditor, editorLayout, Terminal, termLayout, type EditorLine, type TermEntry} from '../components/Code';
import {Device} from '../components/Device';
import {EndCard} from '../components/EndCard';
import {KineticText, Sticker} from '../components/Kinetic';
import {Subtitles} from '../components/Lyric';
import {Backdrop, Grain, SafeAreaGuide, Vignette} from '../components/Overlays';
import {camAt} from '../lib/motion';
import {safeRect} from '../lib/safe-area';
import {COLOR, FONT} from '../lib/theme';
import type {BeatMap} from '../lib/timing';
import {zoomThrough, whip} from '../lib/transitions';
import {typeKeys} from '../lib/typing';

/**
 * 15 s vertical promo (hook → problem → product → 3 features → benefit → end card).
 * Shows the product's REAL UI (here: live-built editor/terminal/chat; swap in screen
 * recordings with <Device video=…/>). Voice-over is optional: when `vo` is set, the
 * music ducks under it and `cues` are shown as subtitles in the bottom safe area.
 */
export type PromoProps = {
  brand: string;
  accent: string;
  hook: string[];
  problem: string[];
  features: {tag: string; title: string[]}[];
  benefit: string[];
  tagline: string;
  cta: string;
  music: string;
  vo: string | null;
  cues: {start: number; end: number; text: string}[];
  /** Burn-in subtitles of the VO (most people watch muted). Off when there is no VO. */
  subtitles: boolean;
  beats: BeatMap;
  showGuides?: boolean;
};

// Scene lengths in frames (30 fps). Transitions overlap scenes, so the total is
// sum(scenes) − sum(transitions); Root.tsx computes it with promoDuration().
export const PROMO_SCENES = [48, 66, 72, 72, 72, 54, 81];
export const PROMO_TRANSITIONS = [8, 10, 10, 10, 10, 12];
export const promoDuration = () => PROMO_SCENES.reduce((a, b) => a + b, 0) - PROMO_TRANSITIONS.reduce((a, b) => a + b, 0);

const Tag: React.FC<{text: string; accent: string}> = ({text, accent}) => (
  <div style={{display: 'flex', alignItems: 'center', gap: 18}}>
    <div style={{width: 56, height: 6, background: accent}} />
    <div style={{fontFamily: FONT.mono, fontWeight: 700, fontSize: 32, letterSpacing: 4, color: COLOR.muted}}>{text}</div>
  </div>
);

/** Phone with live UI, top text block, camera move inside the scene. */
const FeatureScene: React.FC<{tag: string; title: string[]; accent: string; ui: React.ReactNode; keys: [number, {s?: number; x?: number; y?: number; rx?: number; ry?: number; rz?: number}][]; hits: number[]}> = ({tag, title, accent, ui, keys, hits}) => {
  const frame = useCurrentFrame();
  const {width, height} = useVideoConfig();
  const r = safeRect(width, height);
  const cam = camAt(frame, keys);
  return (
    <AbsoluteFill>
      <Backdrop accent={accent} />
      <BeatPump hits={hits} scale={0.02} y={6}>
        <Device cam={cam} atX={width / 2} atY={height * 0.74} screenW={1080} screenH={2400}>
          {ui}
        </Device>
      </BeatPump>
      <AbsoluteFill style={{background: `linear-gradient(${COLOR.ink} 0%, ${COLOR.ink} ${(r.y + 330) / height * 100}%, rgba(7,9,13,0) ${(r.y + 480) / height * 100}%)`}} />
      <div style={{position: 'absolute', left: r.x, top: r.y + 10, width: r.w}}>
        <Tag text={tag} accent={accent} />
        <div style={{height: 22}} />
        <KineticText lines={title} size={96} accent={accent} delay={3} />
      </div>
    </AbsoluteFill>
  );
};

const TextScene: React.FC<{lines: string[]; accent: string; size?: number; sticker?: string; hits: number[]}> = ({lines, accent, size = 128, sticker, hits}) => {
  const {width, height} = useVideoConfig();
  const r = safeRect(width, height);
  return (
    <AbsoluteFill>
      <Backdrop accent={accent} />
      <BeatPump hits={hits} scale={0.025} rot={0.8}>
        <div style={{position: 'absolute', left: r.x, top: r.y + r.h * 0.3, width: r.w}}>
          <KineticText lines={lines} size={size} accent={accent} stagger={4} />
          {sticker ? (
            <div style={{marginTop: 36}}>
              <Sticker text={sticker} delay={14} size={84} bg={accent} />
            </div>
          ) : null}
        </div>
      </BeatPump>
    </AbsoluteFill>
  );
};

export const PromoAd: React.FC<PromoProps> = (p) => {
  const {fps, width, height} = useVideoConfig();
  const r = safeRect(width, height);
  const hits = p.beats.kicks?.length ? p.beats.kicks : p.beats.beats;
  // scene start (absolute frame) so BeatPump inside each scene gets local hit times
  const starts: number[] = [];
  PROMO_SCENES.reduce((acc, d, i) => {
    starts.push(acc);
    return acc + d - (PROMO_TRANSITIONS[i] ?? 0);
  }, 0);
  const localHits = (i: number) => hits.map((h) => h - starts[i] / fps);

  // product UI, built live (typed code reads as real)
  const ed = editorLayout(1080, 2400, 40);
  const code: EditorLine[] = [
    {text: 'import {server} from "./app";'},
    {text: ''},
    {keys: typeKeys('server.get("/halo", (req, res) => {', 6, 30, 3)},
    {keys: typeKeys('  res.send("Jalan dari HP!");', 32, 50, 4)},
    {keys: typeKeys('});', 52, 56, 5)},
  ];
  const term: TermEntry[] = [
    {at: 4, cmd: 'npm run dev', typeFor: 10, output: ['~> app@1.0.0 dev', '+✓ server jalan di port 3000'], lineGap: 6},
    {at: 40, cmd: 'curl localhost:3000/halo', typeFor: 12, output: ['Jalan dari HP!']},
  ];
  const chat: ChatMsg[] = [
    {from: 'user', at: 22, text: 'Buatkan endpoint login', typeFor: 18},
    {from: 'agent', at: 40, text: 'Siap. Ini rutenya:', thinking: 10, stream: 10, code: 'server.post("/login", auth);'},
  ];

  const duck = (f: number) => {
    if (!p.vo) return 0.9;
    const t = f / fps;
    const speaking = p.cues.some((c) => t >= c.start - 0.15 && t < c.end + 0.25);
    return speaking ? 0.32 : 0.9;
  };

  return (
    <AbsoluteFill style={{background: COLOR.ink}}>
      <TransitionSeries>
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[0]}>
          <TextScene lines={p.hook} accent={p.accent} size={132} hits={localHits(0)} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={zoomThrough()} timing={linearTiming({durationInFrames: PROMO_TRANSITIONS[0]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[1]}>
          <FeatureScene
            tag="00  MASALAH"
            title={p.problem}
            accent={p.accent}
            hits={localHits(1)}
            ui={<CodeEditor lines={code} layout={ed} filename="server.js" />}
            keys={[[0, {s: 0.8, x: 540, y: 520, rx: 14, ry: -14, rz: -4}], [60, {s: 0.92, x: 560, y: 560, rx: 8, ry: -6, rz: -2}]]}
          />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={whip({direction: 'left'})} timing={springTiming({config: {damping: 200}, durationInFrames: PROMO_TRANSITIONS[1]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[2]}>
          <FeatureScene
            tag={p.features[0].tag}
            title={p.features[0].title}
            accent={p.accent}
            hits={localHits(2)}
            ui={<CodeEditor lines={code} layout={ed} filename="server.js" />}
            keys={[[0, {s: 1.05, x: 640, y: 420, rx: 10, ry: 8, rz: 2}], [70, {s: 1.18, x: 700, y: 460, rx: 6, ry: 4, rz: 1}]]}
          />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={whip({direction: 'left'})} timing={springTiming({config: {damping: 200}, durationInFrames: PROMO_TRANSITIONS[2]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[3]}>
          <FeatureScene
            tag={p.features[1].tag}
            title={p.features[1].title}
            accent={p.accent}
            hits={localHits(3)}
            ui={<Terminal entries={term} layout={termLayout(1080, 2400, 40)} />}
            keys={[[0, {s: 1.05, x: 600, y: 300, rx: 10, ry: -8, rz: -2}], [70, {s: 1.15, x: 640, y: 330, rx: 6, ry: -3, rz: -1}]]}
          />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={whip({direction: 'left'})} timing={springTiming({config: {damping: 200}, durationInFrames: PROMO_TRANSITIONS[3]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[4]}>
          <FeatureScene
            tag={p.features[2].tag}
            title={p.features[2].title}
            accent={p.accent}
            hits={localHits(4)}
            ui={<Chat messages={chat} width={1080} height={2400} fontSize={44} />}
            keys={[[0, {s: 0.88, x: 520, y: 2020, rx: 10, ry: 8, rz: 2}], [70, {s: 0.96, x: 520, y: 2060, rx: 6, ry: 4, rz: 1}]]}
          />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={zoomThrough({zoom: 1.2})} timing={linearTiming({durationInFrames: PROMO_TRANSITIONS[4]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[5]}>
          <TextScene lines={p.benefit} accent={p.accent} size={120} sticker="Gratis dicoba" hits={localHits(5)} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition presentation={fade()} timing={linearTiming({durationInFrames: PROMO_TRANSITIONS[5]})} />
        <TransitionSeries.Sequence durationInFrames={PROMO_SCENES[6]}>
          <EndCard name={p.brand} tagline={p.tagline} cta={p.cta} accent={p.accent} durationInFrames={PROMO_SCENES[6]} />
        </TransitionSeries.Sequence>
      </TransitionSeries>
      {p.subtitles ? (
        <div style={{position: 'absolute', left: r.x, width: r.w, top: r.y + r.h - 150}}>
          <Subtitles cues={p.cues} width={r.w} />
        </div>
      ) : null}
      <Vignette strength={0.4} />
      <Grain opacity={0.05} />
      <Audio src={staticFile(p.music)} volume={duck} />
      {p.vo ? <Audio src={staticFile(p.vo)} /> : null}
      {p.showGuides ? <SafeAreaGuide /> : null}
    </AbsoluteFill>
  );
};
