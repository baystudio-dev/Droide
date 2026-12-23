import React from 'react';
import {interpolate, useCurrentFrame, useVideoConfig} from 'remotion';
import {springAt} from '../lib/motion';
import {FONT} from '../lib/theme';
import {cursorOn, typedAt, typeKeys, type TypeKey} from '../lib/typing';

/**
 * Generic AI-agent chat. User messages are typed in the input box first, then sent;
 * agent replies show a thinking indicator, then stream in. Bubbles stack from the bottom
 * (newest just above the input), so the camera can stay on the lower part of the screen.
 */
export type ChatMsg = {
  from: 'user' | 'agent';
  /** Frame the bubble appears (user: moment of Send; agent: first streamed char). */
  at: number;
  text: string;
  /** user: frames spent typing in the input box before `at`. */
  typeFor?: number;
  /** agent: frames of the thinking dots before `at`. */
  thinking?: number;
  /** agent: frames to stream the whole text. */
  stream?: number;
  /** Exact typing keys (frames): user = typing in the input box, agent = streamed text. Use for lyrics. */
  keys?: TypeKey[];
  /** Optional code block shown under an agent reply. */
  code?: string;
};

export type ChatTheme = {bg: string; header: string; user: string; userText: string; agent: string; agentText: string; input: string; muted: string; accent: string};

export const CHAT_DARK: ChatTheme = {bg: '#0E1015', header: '#14171E', user: '#2F7BFF', userText: '#FFFFFF', agent: '#1B1F28', agentText: '#E8E9EE', input: '#171A22', muted: '#7D8594', accent: '#2F7BFF'};

export const Chat: React.FC<{
  messages: ChatMsg[];
  width: number;
  height: number;
  fontSize?: number;
  title?: string;
  theme?: ChatTheme;
  placeholder?: string;
}> = ({messages, width, height, fontSize = 38, title = 'Agent', theme = CHAT_DARK, placeholder = 'Tanya apa saja…'}) => {
  const frame = useCurrentFrame();
  const {fps} = useVideoConfig();
  const fs = fontSize;
  // what is in the input box right now
  const typing = messages.find((m) => m.from === 'user' && frame >= m.at - (m.typeFor ?? 0) && frame < m.at);
  const inputKeys = typing ? (typing.keys ?? typeKeys(typing.text, typing.at - (typing.typeFor ?? 0), typing.at - 3, typing.at)) : null;
  const inputText = inputKeys ? typedAt(frame, inputKeys) : '';
  const thinkingMsg = messages.find((m) => m.from === 'agent' && frame >= m.at - (m.thinking ?? 0) && frame < m.at);
  const shown = messages.filter((m) => frame >= m.at);
  return (
    <div style={{position: 'relative', width, height, background: theme.bg, overflow: 'hidden', fontFamily: FONT.ui}}>
      <div style={{position: 'absolute', top: 0, left: 0, right: 0, height: fs * 3.2, background: theme.header, display: 'flex', alignItems: 'center', gap: fs * 0.5, padding: `0 ${fs * 0.9}px`, borderBottom: '2px solid rgba(255,255,255,0.06)'}}>
        <div style={{width: fs * 1.3, height: fs * 1.3, borderRadius: 99, background: theme.accent, display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#fff', fontWeight: 900, fontSize: fs * 0.6}}>AI</div>
        <div style={{color: theme.agentText, fontWeight: 600, fontSize: fs * 0.8}}>{title}</div>
      </div>
      <div style={{position: 'absolute', left: fs * 0.7, right: fs * 0.7, top: fs * 3.6, bottom: fs * 3.4, display: 'flex', flexDirection: 'column', justifyContent: 'flex-end', gap: fs * 0.5}}>
        {shown.map((m, i) => {
          const sp = springAt(frame, fps, 'snappy', m.at);
          const txt = m.from === 'agent' && m.keys ? typedAt(frame, m.keys) : m.from === 'agent' ? m.text.slice(0, Math.ceil(interpolate(frame, [m.at, m.at + (m.stream ?? 1)], [0, m.text.length], {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'}))) : m.text;
          const user = m.from === 'user';
          const codeOn = m.code && txt.length === m.text.length;
          return (
            <div key={i} style={{alignSelf: user ? 'flex-end' : 'flex-start', maxWidth: '86%', transform: `translateY(${(1 - sp) * 30}px) scale(${0.96 + 0.04 * sp})`, transformOrigin: user ? 'right bottom' : 'left bottom', opacity: sp}}>
              <div style={{background: user ? theme.user : theme.agent, color: user ? theme.userText : theme.agentText, fontSize: fs, lineHeight: 1.35, padding: `${fs * 0.45}px ${fs * 0.6}px`, borderRadius: fs * 0.7, borderBottomRightRadius: user ? fs * 0.2 : fs * 0.7, borderBottomLeftRadius: user ? fs * 0.7 : fs * 0.2, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere'}}>
                {txt}
              </div>
              {codeOn ? (
                <div style={{marginTop: fs * 0.3, background: '#0A0C10', border: '2px solid rgba(255,255,255,0.08)', borderRadius: fs * 0.4, padding: `${fs * 0.4}px ${fs * 0.5}px`, fontFamily: FONT.mono, fontSize: fs * 0.72, color: '#C9D1D9', whiteSpace: 'pre'}}>{m.code}</div>
              ) : null}
            </div>
          );
        })}
        {thinkingMsg ? (
          <div style={{alignSelf: 'flex-start', display: 'flex', gap: fs * 0.25, padding: `${fs * 0.5}px ${fs * 0.6}px`, background: theme.agent, borderRadius: fs * 0.7}}>
            {[0, 1, 2].map((d) => (
              <div key={d} style={{width: fs * 0.3, height: fs * 0.3, borderRadius: 99, background: theme.muted, transform: `translateY(${Math.sin((frame / fps) * 9 - d * 0.9) * fs * 0.12}px)`}} />
            ))}
          </div>
        ) : null}
      </div>
      <div style={{position: 'absolute', left: fs * 0.6, right: fs * 0.6, bottom: fs * 0.7, height: fs * 2.2, background: theme.input, borderRadius: fs * 1.1, display: 'flex', alignItems: 'center', padding: `0 ${fs * 0.7}px`, border: '2px solid rgba(255,255,255,0.08)'}}>
        {/* keep the END of long input visible (what is being typed now) */}
        <div style={{flex: 1, fontSize: fs * 0.85, color: inputText ? theme.agentText : theme.muted, whiteSpace: 'pre', overflow: 'hidden'}}>
          {(() => {
            const cap = Math.floor((width - fs * 4.6) / (fs * 0.85 * 0.52));
            const shownText = inputText.length > cap ? '…' + inputText.slice(inputText.length - cap + 1) : inputText;
            return shownText || placeholder;
          })()}
          {typing ? <span style={{display: 'inline-block', width: 3, height: fs * 0.95, marginLeft: 2, background: theme.accent, verticalAlign: 'text-bottom', opacity: cursorOn(frame, fps, inputKeys ?? undefined) ? 1 : 0}} /> : null}
        </div>
        <div style={{width: fs * 1.4, height: fs * 1.4, borderRadius: 99, background: inputText ? theme.accent : 'rgba(255,255,255,0.1)', marginLeft: fs * 0.4}} />
      </div>
    </div>
  );
};
