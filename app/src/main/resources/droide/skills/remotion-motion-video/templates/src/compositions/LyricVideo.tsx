import React from 'react';
import {AbsoluteFill, Audio, Sequence, staticFile, useCurrentFrame, useVideoConfig} from 'remotion';
import {TiltCamera, zoomToFit} from '../components/Camera';
import {Chat, type ChatMsg} from '../components/Chat';
import {activeEditorLine, CodeEditor, editorCursor, editorLayout, MONO_ADVANCE, Terminal, termCursor, termLayout, termRows, type EditorLine, type TermEntry} from '../components/Code';
import {EndCard} from '../components/EndCard';
import {LyricCaption} from '../components/Lyric';
import {Grain, SafeAreaGuide, Vignette} from '../components/Overlays';
import {Shot} from '../components/Shot';
import {chunkWords, type Lyrics} from '../lib/lyrics';
import {camAt, follow, springImpulse} from '../lib/motion';
import {safeRect} from '../lib/safe-area';
import {secToFrame, type BeatMap} from '../lib/timing';
import {keysFromWords, typedAt, typeKeys} from '../lib/typing';

/**
 * Lyric video, "phone POV" style: the camera is close and tilted over real-looking app UI,
 * and the lyrics are TYPED in sync with the singer — terminal → editor → agent chat →
 * pull-back → end card. Nothing on screen looks like an ad.
 *
 * Scene plan is data-driven: each lyric line is assigned to a scene in `plan`.
 * Every typed word appears at its sung time (keysFromWords), never early or late.
 */
export type LyricVideoProps = {
  lyrics: Lyrics;
  beats: BeatMap;
  audio: string; // file in public/
  /** Which scene shows each lyric line (by index). */
  plan: ('terminal' | 'editor' | 'chat-user' | 'chat-agent')[];
  /** Seconds where the pull-back + end card start. */
  outro: number;
  name: string;
  tagline?: string;
  filename?: string;
  /** Also show the line as a big karaoke caption in the lower safe area. */
  bigCaption?: boolean;
  showGuides?: boolean;
};

const PROMPT = '$';
/** Max characters of lyric per typed row (longer lines wrap to the next row). */
const MAX_CHARS = 18;
const FS = 38; // code font size on the stage
const kickHits = (b: BeatMap) => (b.kicks?.length ? b.kicks : b.beats);

/** Camera that frames the lyric span [x0, x1] of the active row, tilted, with beat sway. */
const useLyricCam = (target: (f: number) => {x0: number; x1: number; y: number}, from: number, beats: BeatMap, tilt: {rx: number; ry: number; rz: number}) => {
  const frame = useCurrentFrame();
  const {fps, width, height} = useVideoConfig();
  const safe = safeRect(width, height);
  const fit = width * 0.82;
  const fx = follow(frame, (f) => (target(f).x0 + target(f).x1) / 2, {fps, halfLife: 0.16});
  const fy = follow(frame, (f) => target(f).y, {fps, halfLife: 0.12});
  const z = follow(frame, (f) => zoomToFit(target(f).x0, target(f).x1 + 40, fit, 1.2, 2.3), {fps, halfLife: 0.22});
  const t = (frame + from) / fps;
  const k = springImpulse(t, kickHits(beats), {freq: 2.6, damping: 0.5});
  const n = kickHits(beats).filter((h) => h <= t).length;
  const sway = n % 2 ? 1 : -1;
  return {focusX: fx, focusY: fy, zoom: z * (1 + 0.025 * k), rx: tilt.rx, ry: tilt.ry + sway * 1.2 * k, rz: tilt.rz + sway * 0.5 * k, anchorY: safe.y + safe.h * 0.45};
};

const TerminalScene: React.FC<{entries: TermEntry[]; from: number; beats: BeatMap}> = ({entries, from, beats}) => {
  const {width, height} = useVideoConfig();
  const L = termLayout(width, height, FS);
  const target = (f: number) => {
    const c = termCursor(entries, f, L, PROMPT);
    // frame whole rows from their left edge (command and output rows share x0, so the camera
    // doesn't jump at Enter) and include the previous row, so no lyric is cut on either side
    const rows = termRows(entries, f);
    const rowLen = (r?: {text: string; kind: string}) => (r ? (r.kind === 'prompt' ? PROMPT.length + 1 : 0) + r.text.length : 0);
    const widest = Math.max(...rows.slice(-3).map(rowLen), 0);
    return {x0: c.rowStartX, x1: Math.max(c.x, c.rowStartX + widest * L.fontSize * MONO_ADVANCE), y: c.y - L.lineHeight * 0.5};
  };
  const cam = useLyricCam(target, from, beats, {rx: 12, ry: -9, rz: -3});
  return (
    <TiltCamera stageW={width} stageH={height} {...cam} dof={8}>
      <Terminal entries={entries} layout={L} prompt={PROMPT} title="bash — ~/lagu" />
    </TiltCamera>
  );
};

const EditorScene: React.FC<{lines: EditorLine[]; from: number; beats: BeatMap; filename: string}> = ({lines, from, beats, filename}) => {
  const {width, height} = useVideoConfig();
  const L = editorLayout(width, height, FS);
  const target = (f: number) => {
    const c = editorCursor(lines, f, L);
    // include the previous row (the first half of a wrapped lyric) so it is never cut
    const a = activeEditorLine(lines, f);
    const prev = lines[a - 1]?.keys ? typedAt(f, lines[a - 1].keys!) : '';
    const indent = (s: string) => s.length - s.trimStart().length;
    const x0 = Math.min(c.rowStartX, c.rowStartX + (prev ? (indent(prev) - (c.rowStartX - (L.gutter + L.fontSize * 0.6)) / (L.fontSize * MONO_ADVANCE)) * L.fontSize * MONO_ADVANCE : 0));
    const x1 = Math.max(c.x, L.gutter + L.fontSize * 0.6 + prev.length * L.fontSize * MONO_ADVANCE);
    return {x0, x1, y: c.y - (prev ? L.lineHeight * 0.5 : 0)};
  };
  const cam = useLyricCam(target, from, beats, {rx: 10, ry: 10, rz: 3});
  return (
    <TiltCamera stageW={width} stageH={height} {...cam} dof={8}>
      <CodeEditor lines={lines} layout={L} filename={filename} />
    </TiltCamera>
  );
};

const ChatScene: React.FC<{messages: ChatMsg[]; from: number; beats: BeatMap; keys: [number, {s?: number; y?: number; rx?: number; ry?: number; rz?: number}][]}> = ({messages, from, beats, keys}) => {
  const frame = useCurrentFrame();
  const {width, height, fps} = useVideoConfig();
  const safe = safeRect(width, height);
  const c = camAt(frame, keys);
  const t = (frame + from) / fps;
  const k = springImpulse(t, kickHits(beats), {freq: 2.6, damping: 0.5});
  return (
    <TiltCamera stageW={width} stageH={height} focusX={width / 2} focusY={c.y} zoom={c.s * (1 + 0.02 * k) * (1 + 0.0012 * frame)} rx={c.rx} ry={c.ry} rz={c.rz} anchorY={safe.y + safe.h * 0.5} dof={7} sharp={[0.75, 0.32]}>
      {/* chat a bit narrower than the stage, so zoom + tilt never push a bubble off-screen */}
      <div style={{position: 'absolute', left: width * 0.07, top: 0}}>
        <Chat messages={messages} width={width * 0.86} height={height} fontSize={50} title="Agent" />
      </div>
    </TiltCamera>
  );
};

export const LyricVideo: React.FC<LyricVideoProps> = ({lyrics, beats, audio, plan, outro, name, tagline, filename = 'lagu.js', bigCaption, showGuides}) => {
  const {fps, durationInFrames, height, width} = useVideoConfig();
  const safe = safeRect(width, height);
  const F = (s: number) => secToFrame(s, fps);
  const lines = lyrics.lines;
  const outroF = F(outro);

  // ---- group consecutive lines into scenes ----
  type Block = {kind: string; from: number; to: number; idx: number[]};
  const blocks: Block[] = [];
  plan.forEach((kind, i) => {
    const scene = kind.startsWith('chat') ? 'chat' : kind;
    const prev = blocks[blocks.length - 1];
    if (prev && prev.kind === scene) prev.idx.push(i);
    else blocks.push({kind: scene, from: 0, to: 0, idx: [i]});
  });
  // scene boundaries: start at the first beat ≥ 1 beat before its first lyric (or 0)
  blocks.forEach((b, j) => {
    const first = lines[b.idx[0]];
    const startS = j === 0 ? 0 : Math.max(0, first.start - 0.5);
    b.from = F(startS);
  });
  blocks.forEach((b, j) => (b.to = j + 1 < blocks.length ? blocks[j + 1].from : outroF));

  const scenes = blocks.map((b, j) => {
    const dur = b.to - b.from;
    const local = (s: number) => F(s) - b.from;
    let el: React.ReactNode = null;
    if (b.kind === 'terminal') {
      const entries: TermEntry[] = [];
      if (j === 0) entries.push({at: 4, cmd: 'play lagu.mp3 --lirik', typeFor: 18, output: ['~♪ memutar lagu.mp3 …']});
      b.idx.forEach((i) => {
        chunkWords(lines[i], MAX_CHARS).forEach((chunk) => {
          const wf = chunk.map((w) => ({f: F(w.t) - b.from, text: w.text}));
          const pre = 'echo "';
          const keys = keysFromWords(wf, pre, 6);
          keys.unshift([Math.max(0, wf[0].f - 8), ''], [Math.max(1, wf[0].f - 2), pre]);
          const last = keys[keys.length - 1];
          keys.push([last[0] + 2, last[1] + '"']);
          entries.push({at: Math.max(0, wf[0].f - 8), cmd: last[1] + '"', keys, output: [chunk.map((w) => w.text).join(' ')], enterDelay: 3});
        });
      });
      el = <TerminalScene entries={entries} from={b.from} beats={beats} />;
    } else if (b.kind === 'editor') {
      const ed: EditorLine[] = [
        {text: '// ' + name.toLowerCase() + ' — lirik.js'},
        {text: 'export function lagu() {'},
      ];
      b.idx.forEach((i, k) => {
        chunkWords(lines[i], MAX_CHARS).forEach((chunk, c) => {
          const wf = chunk.map((w) => ({f: F(w.t) - b.from, text: w.text}));
          const pre = c === 0 ? `  let l${k + 1} = "` : '    + " ';
          const keys = keysFromWords(wf, pre, 6);
          keys.unshift(...typeKeys(pre, Math.max(0, wf[0].f - 12), Math.max(1, wf[0].f - 1), i * 10 + c));
          const last = keys[keys.length - 1];
          const isLast = c === chunkWords(lines[i], MAX_CHARS).length - 1;
          keys.push([last[0] + 3, last[1] + (isLast ? '";' : '"')]);
          ed.push({keys});
        });
      });
      el = <EditorScene lines={ed} from={b.from} beats={beats} filename={filename} />;
    } else {
      const msgs: ChatMsg[] = [];
      const keys: [number, {s?: number; y?: number; rx?: number; ry?: number; rz?: number}][] = [[0, {s: 1.12, y: height - 140, rx: 14, ry: -6, rz: -2}]];
      b.idx.forEach((i) => {
        const l = lines[i];
        if (plan[i] === 'chat-user') {
          // typed in the input box while sung, sent at the end of the line
          const wf = l.words.map((w) => ({f: F(w.t) - b.from, text: w.text}));
          msgs.push({from: 'user', at: local(l.end) - 2, text: l.text, typeFor: local(l.end) - 2 - local(l.start), keys: keysFromWords(wf, '', 6)});
          keys.push([local(l.end) - 6, {s: 1.12, y: height - 140}], [local(l.end) + 6, {s: 1.02, y: height - 460, rx: 10, ry: 6, rz: 2}]);
        } else {
          const wf = l.words.map((w) => ({f: F(w.t) - b.from, text: w.text}));
          msgs.push({from: 'agent', at: local(l.start), text: l.text, thinking: 12, keys: keysFromWords(wf, '', 5)});
          keys.push([local(l.start) + 8, {s: 1.04, y: height - 520, rx: 9, ry: 8, rz: 2}]);
        }
      });
      el = <ChatScene messages={msgs} from={b.from} beats={beats} keys={keys} />;
    }
    return (
      <Sequence key={j} from={b.from} durationInFrames={dur}>
        <Shot dur={dur}>{el}</Shot>
      </Sequence>
    );
  });

  return (
    <AbsoluteFill style={{background: '#05060A'}}>
      {scenes}
      <Sequence from={outroF} durationInFrames={durationInFrames - outroF}>
        <EndCard name={name} tagline={tagline} durationInFrames={durationInFrames - outroF} />
      </Sequence>
      <Vignette strength={0.45} />
      {bigCaption ? (
        <Sequence durationInFrames={outroF}>
          <div style={{position: 'absolute', left: safe.x, top: safe.y + safe.h - 300, width: safe.w}}>
            <LyricCaption lyrics={lyrics} width={safe.w} maxSize={104} />
          </div>
        </Sequence>
      ) : null}
      <Grain opacity={0.05} />
      <Audio src={staticFile(audio)} />
      {showGuides ? <SafeAreaGuide /> : null}
    </AbsoluteFill>
  );
};
