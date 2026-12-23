import React from 'react';
import {useCurrentFrame, useVideoConfig} from 'remotion';
import {CODE, FONT} from '../lib/theme';
import {cursorOn, typedAt, type TypeKey} from '../lib/typing';

/**
 * Real-looking code and terminal UI, built from DOM text (sharp at any zoom).
 * Monospace metrics are exact (JetBrains Mono advance = 0.6 em), so cursor positions are
 * computed without measuring the DOM — the camera can follow them deterministically.
 */
export const MONO_ADVANCE = 0.6;

const KEYWORDS = new Set(
  'const let var function return if else for while do switch case break continue new class extends import from export default async await try catch finally throw typeof instanceof in of true false null undefined this yield fun val def echo sudo cd ls cat grep npm npx git'.split(' '),
);

type Tok = {t: string; c: string};

/** Tiny JS/shell-ish highlighter: strings, comments, numbers, keywords, calls, punctuation. */
export const highlight = (src: string, theme = CODE): Tok[] => {
  const out: Tok[] = [];
  const re = /(\/\/.*$|#.*$)|("(?:[^"\\]|\\.)*"?|'(?:[^'\\]|\\.)*'?|`(?:[^`\\]|\\.)*`?)|(\b\d+(?:\.\d+)?\b)|([A-Za-z_$][\w$]*)|([{}()[\];,.=+\-*/<>!&|:?%])|(\s+)|(.)/gm;
  let m: RegExpExecArray | null;
  while ((m = re.exec(src))) {
    const [all, com, str, num, id, punct, ws] = m;
    if (com) out.push({t: all, c: theme.comment});
    else if (str) out.push({t: all, c: theme.string});
    else if (num) out.push({t: all, c: theme.number});
    else if (id) {
      const next = src.slice(re.lastIndex).match(/^\s*\(/);
      out.push({t: all, c: KEYWORDS.has(id) ? theme.keyword : next ? theme.fn : theme.text});
    } else if (punct) out.push({t: all, c: theme.punct});
    else if (ws) out.push({t: all, c: theme.text});
    else out.push({t: all, c: theme.text});
  }
  return out;
};

export const CodeText: React.FC<{text: string; theme?: typeof CODE; plain?: boolean; color?: string}> = ({text, theme = CODE, plain, color}) =>
  plain ? (
    <span style={{color: color ?? theme.text}}>{text}</span>
  ) : (
    <>
      {highlight(text, theme).map((tk, i) => (
        <span key={i} style={{color: tk.c}}>
          {tk.t}
        </span>
      ))}
    </>
  );

export const Cursor: React.FC<{on: boolean; size: number; color?: string; block?: boolean}> = ({on, size, color = CODE.cursor, block}) => (
  <span
    style={{
      display: 'inline-block',
      width: block ? size * MONO_ADVANCE : Math.max(3, size * 0.09),
      height: size * 1.15,
      marginLeft: block ? 0 : 1,
      verticalAlign: 'text-bottom',
      background: color,
      opacity: on ? 1 : 0,
      borderRadius: 2,
    }}
  />
);

// ---------------------------------------------------------------- Terminal

export type TermEntry = {
  /** Frame the command starts being typed. */
  at: number;
  cmd: string;
  /** Frames to type the command (default: 1.6 chars/frame-ish). Or pass exact keys. */
  typeFor?: number;
  keys?: TypeKey[];
  /** Output lines, shown after Enter. Prefix "!" for error colour, "~" for muted, "+" for success. */
  output?: string[];
  /** Frames between the end of typing and the output (Enter). Default 4. */
  enterDelay?: number;
  /** Frames between output lines (streaming). Default 0 = all at once. */
  lineGap?: number;
};

export type TermLayout = {x: number; y: number; w: number; h: number; fontSize: number; lineHeight: number; padX: number; padTop: number};

export const termLayout = (w: number, h: number, fontSize = 34, x = 0, y = 0): TermLayout => ({x, y, w, h, fontSize, lineHeight: Math.round(fontSize * 1.5), padX: Math.round(fontSize * 1.1), padTop: Math.round(fontSize * 3.2)});

const entryKeys = (e: TermEntry): TypeKey[] => e.keys ?? [[e.at, ''], [e.at + (e.typeFor ?? Math.max(6, Math.round(e.cmd.length / 1.6))), e.cmd]];

type Row = {text: string; kind: 'prompt' | 'out'; color?: string; typing?: boolean; keys?: TypeKey[]};

/** Rows visible at a frame (used by the component and by the camera helper). */
export const termRows = (entries: TermEntry[], frame: number): Row[] => {
  const rows: Row[] = [];
  for (const e of entries) {
    if (frame < e.at) break;
    const keys = entryKeys(e);
    const typed = typedAt(frame, keys);
    const doneAt = keys[keys.length - 1][0];
    rows.push({text: typed, kind: 'prompt', typing: frame < doneAt + (e.enterDelay ?? 4), keys});
    const outAt = doneAt + (e.enterDelay ?? 4);
    (e.output ?? []).forEach((line, i) => {
      if (frame >= outAt + i * (e.lineGap ?? 0)) {
        const c = line[0];
        const color = c === '!' ? '#FF6B6B' : c === '~' ? CODE.comment : c === '+' ? '#37D67A' : undefined;
        rows.push({text: color ? line.slice(1) : line, kind: 'out', color});
      }
    });
  }
  return rows;
};

/** Cursor position in the terminal's own coordinates (for TiltCamera focus). */
export const termCursor = (entries: TermEntry[], frame: number, L: TermLayout, prompt: string) => {
  const rows = termRows(entries, frame);
  const maxRows = Math.floor((L.h - L.padTop - L.fontSize) / L.lineHeight);
  const scroll = Math.max(0, rows.length - maxRows);
  const last = rows[rows.length - 1];
  const r = Math.max(0, rows.length - 1 - scroll);
  const chars = last ? (last.kind === 'prompt' ? prompt.length + 1 + last.text.length : last.text.length) : prompt.length + 1;
  const rowStartX = L.x + L.padX;
  const isPrompt = !last || last.kind === 'prompt';
  return {
    x: rowStartX + chars * L.fontSize * MONO_ADVANCE,
    y: L.y + L.padTop + r * L.lineHeight + L.lineHeight / 2,
    rowStartX,
    /** where the typed command (prompt rows) or the output text starts */
    textStartX: rowStartX + (isPrompt ? (prompt.length + 1) * L.fontSize * MONO_ADVANCE : 0),
    kind: isPrompt ? ('prompt' as const) : ('out' as const),
  };
};

export const Terminal: React.FC<{
  entries: TermEntry[];
  layout: TermLayout;
  title?: string;
  prompt?: string;
  theme?: typeof CODE;
}> = ({entries, layout: L, title = 'bash — ~/project', prompt = '~/project $', theme = CODE}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const rows = termRows(entries, frame);
  const maxRows = Math.floor((L.h - L.padTop - L.fontSize) / L.lineHeight);
  const scroll = Math.max(0, rows.length - maxRows);
  return (
    <div style={{position: 'absolute', left: L.x, top: L.y, width: L.w, height: L.h, background: theme.bg, borderRadius: L.fontSize * 0.7, overflow: 'hidden', boxShadow: `inset 0 0 0 2px ${theme.sep}`}}>
      <div style={{height: L.fontSize * 2, display: 'flex', alignItems: 'center', gap: L.fontSize * 0.4, padding: `0 ${L.padX}px`, background: theme.bar, borderBottom: `2px solid ${theme.sep}`}}>
        {['#FF5F57', '#FEBC2E', '#28C840'].map((c) => (
          <div key={c} style={{width: L.fontSize * 0.45, height: L.fontSize * 0.45, borderRadius: 99, background: c}} />
        ))}
        <div style={{marginLeft: L.fontSize * 0.5, fontFamily: FONT.ui, fontWeight: 600, fontSize: L.fontSize * 0.62, color: theme.lineNo}}>{title}</div>
      </div>
      {rows.slice(scroll).map((row, i) => {
        const isLast = i === rows.length - scroll - 1;
        return (
          <div key={i} style={{position: 'absolute', left: L.padX, top: L.padTop + i * L.lineHeight - L.fontSize * 0.75, fontFamily: FONT.mono, fontSize: L.fontSize, lineHeight: `${L.lineHeight}px`, whiteSpace: 'pre', color: row.color ?? theme.text}}>
            {row.kind === 'prompt' ? (
              <>
                <span style={{color: '#37D67A'}}>{prompt}</span> <CodeText text={row.text} theme={theme} />
              </>
            ) : (
              <span>{row.text}</span>
            )}
            {isLast ? <Cursor on={cursorOn(frame, fps, row.keys)} size={L.fontSize} block color={theme.text} /> : null}
          </div>
        );
      })}
    </div>
  );
};

// ---------------------------------------------------------------- Code editor

export type EditorLine = {
  /** Already on screen from the start. */
  text?: string;
  /** Or typed with keys (line appears at its first key). */
  keys?: TypeKey[];
  /** Plain colour (no highlighting), e.g. lyrics in a comment. */
  plain?: boolean;
};

export type Popup = {line: number; at: number; until: number; col: number; items: {label: string; detail?: string}[]; selected?: [number, number][]};

export type EditorLayout = {x: number; y: number; w: number; h: number; fontSize: number; lineHeight: number; gutter: number; top: number};

export const editorLayout = (w: number, h: number, fontSize = 34, x = 0, y = 0): EditorLayout => ({
  x,
  y,
  w,
  h,
  fontSize,
  lineHeight: Math.round(fontSize * 1.55),
  gutter: Math.round(fontSize * 2.6),
  top: Math.round(fontSize * 4.2),
});

const lineVisible = (l: EditorLine, frame: number) => l.text !== undefined || (l.keys !== undefined && frame >= l.keys[0][0]);
const lineText = (l: EditorLine, frame: number) => (l.keys ? typedAt(frame, l.keys) : (l.text ?? ''));

/** Index of the line being typed (or last typed) at a frame. */
export const activeEditorLine = (lines: EditorLine[], frame: number) => {
  let a = -1;
  lines.forEach((l, i) => {
    if (l.keys && frame >= l.keys[0][0]) a = i;
  });
  return a;
};

const editorScroll = (lines: EditorLine[], frame: number, L: EditorLayout) => {
  const visible = lines.filter((l) => lineVisible(l, frame)).length;
  const maxRows = Math.floor((L.h - L.top - L.fontSize) / L.lineHeight);
  return Math.max(0, visible - maxRows);
};

/** Cursor in editor coordinates, plus the x where the line's text starts. */
export const editorCursor = (lines: EditorLine[], frame: number, L: EditorLayout) => {
  const a = Math.max(0, activeEditorLine(lines, frame));
  let row = 0;
  for (let i = 0; i < a; i++) if (lineVisible(lines[i], frame)) row++;
  row -= editorScroll(lines, frame, L);
  const t = lines[a] ? lineText(lines[a], frame) : '';
  const lead = t.length - t.trimStart().length;
  const x0 = L.x + L.gutter + L.fontSize * 0.6;
  return {x: x0 + t.length * L.fontSize * MONO_ADVANCE, y: L.y + L.top + row * L.lineHeight + L.lineHeight / 2, rowStartX: x0 + lead * L.fontSize * MONO_ADVANCE};
};

export const CodeEditor: React.FC<{
  lines: EditorLine[];
  layout: EditorLayout;
  filename?: string;
  language?: string;
  popups?: Popup[];
  theme?: typeof CODE;
}> = ({lines, layout: L, filename = 'main.js', language = 'JavaScript', popups = [], theme = CODE}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const a = activeEditorLine(lines, frame);
  const scroll = editorScroll(lines, frame, L);
  let row = -scroll;
  const fs = L.fontSize;
  return (
    <div style={{position: 'absolute', left: L.x, top: L.y, width: L.w, height: L.h, background: theme.bg, borderRadius: fs * 0.7, overflow: 'hidden', boxShadow: `inset 0 0 0 2px ${theme.sep}`}}>
      {/* tab bar */}
      <div style={{height: fs * 2.2, display: 'flex', alignItems: 'flex-end', background: theme.bar, borderBottom: `2px solid ${theme.sep}`}}>
        <div style={{display: 'flex', alignItems: 'center', gap: fs * 0.35, padding: `0 ${fs * 0.8}px`, height: fs * 1.8, background: theme.bg, borderTop: `3px solid ${theme.cursor}`}}>
          <span style={{fontFamily: FONT.mono, fontWeight: 700, fontSize: fs * 0.5, color: '#1b1b1b', background: '#F5C518', padding: '1px 5px', borderRadius: 4}}>JS</span>
          <span style={{fontFamily: FONT.ui, fontWeight: 600, fontSize: fs * 0.62, color: theme.text}}>{filename}</span>
        </div>
        <div style={{marginLeft: 'auto', marginRight: fs * 0.6, marginBottom: fs * 0.45, fontFamily: FONT.ui, fontSize: fs * 0.52, color: theme.lineNo}}>{language}</div>
      </div>
      {lines.map((l, i) => {
        if (!lineVisible(l, frame)) return null;
        const r = row++;
        if (r < 0) return null;
        const y = L.top + r * L.lineHeight;
        const t = lineText(l, frame);
        const active = i === a;
        return (
          <div key={i} style={{position: 'absolute', left: 0, right: 0, top: y - L.lineHeight / 2, height: L.lineHeight, background: active ? theme.activeLine : undefined}}>
            <div style={{position: 'absolute', left: 0, width: L.gutter, textAlign: 'right', fontFamily: FONT.mono, fontSize: fs * 0.8, lineHeight: `${L.lineHeight}px`, color: active ? theme.text : theme.lineNo}}>{i + 1}</div>
            <div style={{position: 'absolute', left: L.gutter + fs * 0.6, fontFamily: FONT.mono, fontSize: fs, lineHeight: `${L.lineHeight}px`, whiteSpace: 'pre'}}>
              <CodeText text={t} theme={theme} plain={l.plain} />
              {active ? <Cursor on={cursorOn(frame, fps, l.keys)} size={fs} color={theme.cursor} /> : null}
            </div>
          </div>
        );
      })}
      {popups.map((p, k) => {
        if (frame < p.at || frame >= p.until || !lineVisible(lines[p.line], frame)) return null;
        let r = -scroll;
        for (let i = 0; i < p.line; i++) if (lineVisible(lines[i], frame)) r++;
        const sel = (p.selected ?? []).reduce((s, [f, idx]) => (frame >= f ? idx : s), 0);
        const age = frame - p.at;
        return (
          <div
            key={k}
            style={{
              position: 'absolute',
              left: L.gutter + fs * 0.6 + p.col * fs * MONO_ADVANCE,
              top: L.top + (r + 0.6) * L.lineHeight,
              minWidth: fs * 9,
              background: '#22252E',
              border: `2px solid ${theme.sep}`,
              borderRadius: fs * 0.25,
              boxShadow: '0 18px 40px rgba(0,0,0,0.45)',
              padding: `${fs * 0.15}px 0`,
              transform: `translateY(${Math.max(0, 6 - age) * 2}px)`,
              opacity: Math.min(1, age / 3),
            }}
          >
            {p.items.map((it, j) => (
              <div key={j} style={{display: 'flex', gap: fs * 0.6, justifyContent: 'space-between', padding: `${fs * 0.12}px ${fs * 0.4}px`, background: j === sel ? theme.selection : undefined, fontFamily: FONT.mono, fontSize: fs * 0.78}}>
                <span style={{color: theme.text}}>{it.label}</span>
                <span style={{color: theme.lineNo}}>{it.detail ?? ''}</span>
              </div>
            ))}
          </div>
        );
      })}
    </div>
  );
};
