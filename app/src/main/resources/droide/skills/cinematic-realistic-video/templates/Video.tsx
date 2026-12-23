import React, {type CSSProperties, useEffect, useState} from 'react';
import {
  AbsoluteFill,
  Audio,
  Img,
  continueRender,
  delayRender,
  staticFile,
  useCurrentFrame,
} from 'remotion';

// ===========================================================================
// CinematicFilm — template komposisi film 24 s (720 frame @ 30 fps, 1920×1080)
//
// Ganti props lewat defaultProps di Root.tsx dan ganti plate di public/frames/
// hasil bake Three.js (frame-0000.jpg … frame-0719.jpg).
//
// Urutan `acts` WAJIB 6 babak: [ignition, reveal, details, velocity, emotion, endcard].
// Semua gerak deterministik dari useCurrentFrame() — tanpa Math.random/Date.now.
// ===========================================================================

export type Act = {from: number; to: number; index: string; label: string};

export type CinematicFilmProps = {
  title: string;
  subtitle: string;
  kicker: string;
  quote: string;
  kineticWords: string[];
  details: {index: string; label: string; note: string}[];
  specs: {k: string; v: string}[];
  acts: Act[];
  framesDir: string; // folder di public/, mis. 'frames'
  framePrefix: string; // mis. 'frame-' → frame-0000.jpg
  audioSrc: string; // mis. 'audio/rosso-corsa.wav' ('' = tanpa audio)
  accent: string; // warna aksen utama
  bar: number; // tinggi letterbox px (106 ≈ 2.39:1 pada 1080p)
  flashFrames: number[]; // impact flash hangat
  cutFrames: number[]; // wipe anamorphic saat cut
  fadeOutFrom: number; // mulai fade ke hitam
  totalFrames: number;
};

// ---------------------------------------------------------------------------
// Palette, fonts, deterministic helpers (salin/ubah sesuai selera)
// ---------------------------------------------------------------------------
const C = {
  ink: '#050506',
  bone: '#f3ece2',
  boneDim: 'rgba(243,236,226,0.62)',
  boneFaint: 'rgba(243,236,226,0.30)',
  amber: '#eaa45e',
  amberBright: '#ffc27a',
  line: 'rgba(243,236,226,0.18)',
};
const F = {
  display: '"Anton", "Barlow Condensed", sans-serif',
  cond: '"Barlow Condensed", "Arial Narrow", sans-serif',
  serif: '"Cormorant Garamond", Georgia, serif',
  mono: '"JetBrains Mono", "Courier New", monospace',
};

const clamp = (v: number, a = 0, b = 1) => Math.min(b, Math.max(a, v));
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
const up = (f: number, a: number, b: number) => clamp((f - a) / Math.max(b - a, 0.0001));
const easeOutCubic = (t: number) => 1 - Math.pow(1 - clamp(t), 3);
const easeOutExpo = (t: number) => (clamp(t) >= 1 ? 1 : 1 - Math.pow(2, -10 * clamp(t)));
const easeInOutCubic = (t: number) => {
  const x = clamp(t);
  return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
};
/** Deterministic pseudo-random 0..1 (pengganti Math.random). */
const rand = (seed: number) => {
  const x = Math.sin(seed * 127.1 + 311.7) * 43758.5453123;
  return x - Math.floor(x);
};
const pad = (n: number, w = 2) => String(Math.max(0, Math.floor(n))).padStart(w, '0');
const timecode = (frame: number, fps = 30) => {
  const s = Math.floor(frame / fps);
  return `${pad(Math.floor(s / 3600))}:${pad(Math.floor(s / 60) % 60)}:${pad(s % 60)}:${pad(frame % fps)}`;
};

// ---------------------------------------------------------------------------
// Local fonts: public/fonts/*.woff2 (salin dari node_modules/@fontsource/*)
// @font-face + document.fonts.load + delayRender/continueRender = tidak fallback.
// ---------------------------------------------------------------------------
const FACE = (family: string, file: string, weight: number | string, style: 'normal' | 'italic') =>
  `@font-face{font-family:"${family}";src:url("${staticFile(`fonts/${file}`)}") format("woff2");font-weight:${weight};font-style:${style};font-display:block;}`;

const FONT_CSS = [
  FACE('Anton', 'anton.woff2', 400, 'normal'),
  FACE('Barlow Condensed', 'barlow-condensed-400.woff2', 400, 'normal'),
  FACE('Barlow Condensed', 'barlow-condensed-500.woff2', 500, 'normal'),
  FACE('Barlow Condensed', 'barlow-condensed-600.woff2', 600, 'normal'),
  FACE('Barlow Condensed', 'barlow-condensed-700.woff2', 700, 'normal'),
  FACE('Cormorant Garamond', 'cormorant-garamond-400-italic.woff2', 400, 'italic'),
  FACE('Cormorant Garamond', 'cormorant-garamond-500-italic.woff2', 500, 'italic'),
  FACE('Cormorant Garamond', 'cormorant-garamond-600-italic.woff2', 600, 'italic'),
  FACE('JetBrains Mono', 'jetbrains-mono-400.woff2', 400, 'normal'),
  FACE('JetBrains Mono', 'jetbrains-mono-500.woff2', 500, 'normal'),
  FACE('JetBrains Mono', 'jetbrains-mono-700.woff2', 700, 'normal'),
].join('\n');

const FONT_SPECS: Array<[string, string]> = [
  ['400 40px "Anton"', 'ROSSO CORSA 0123456789'],
  ['400 40px "Barlow Condensed"', 'The Art of Speed 0123456789'],
  ['500 40px "Barlow Condensed"', 'The Art of Speed 0123456789'],
  ['600 40px "Barlow Condensed"', 'The Art of Speed 0123456789'],
  ['700 40px "Barlow Condensed"', 'The Art of Speed 0123456789'],
  ['italic 400 40px "Cormorant Garamond"', 'Dove la materia diventa movimento.'],
  ['italic 500 40px "Cormorant Garamond"', 'Dove la materia diventa movimento.'],
  ['italic 600 40px "Cormorant Garamond"', 'Dove la materia diventa movimento.'],
  ['400 40px "JetBrains Mono"', 'ROSSO CORSA 00:00:00:00'],
  ['500 40px "JetBrains Mono"', 'ROSSO CORSA 00:00:00:00'],
  ['700 40px "JetBrains Mono"', 'ROSSO CORSA 00:00:00:00'],
];

let fontsPromise: Promise<void> | null = null;
const loadFonts = () => {
  if (!fontsPromise) {
    fontsPromise = (async () => {
      if (!document.getElementById('film-fonts')) {
        const style = document.createElement('style');
        style.id = 'film-fonts';
        style.textContent = FONT_CSS;
        document.head.appendChild(style);
      }
      await Promise.all(
        FONT_SPECS.map(([spec, sample]) => document.fonts.load(spec, sample).catch(() => undefined)),
      );
      await document.fonts.ready;
    })();
  }
  return fontsPromise;
};

const useFilmFonts = () => {
  const [handle] = useState(() => delayRender('Loading film fonts'));
  useEffect(() => {
    let alive = true;
    loadFonts()
      .catch(() => undefined)
      .then(() => {
        if (alive) continueRender(handle);
      });
    return () => {
      alive = false;
    };
  }, [handle]);
};

// ---------------------------------------------------------------------------
// Plate + grade
// ---------------------------------------------------------------------------
const Plate: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const idx = clamp(Math.round(frame), 0, p.totalFrames - 1);
  const src = staticFile(`${p.framesDir}/${p.framePrefix}${pad(idx, 4)}.jpg`);
  const vel = p.acts[3];
  const inVel = vel ? frame >= vel.from && frame <= vel.to : false;
  const amp = inVel ? 6 : 0.8;
  const dx = (rand(frame * 3.13 + 1) - 0.5) * amp;
  const dy = (rand(frame * 7.77 + 2) - 0.5) * amp * 0.6;
  const rot = inVel ? (rand(frame * 5.55 + 3) - 0.5) * 0.4 : 0;
  const push = 1.03 + 0.02 * (frame / Math.max(1, p.totalFrames));
  return (
    <AbsoluteFill style={{transform: `translate(${dx}px, ${dy}px) scale(${push}) rotate(${rot}deg)`}}>
      <Img src={src} style={{width: '100%', height: '100%', objectFit: 'cover'}} />
    </AbsoluteFill>
  );
};

const Grade: React.FC = () => (
  <AbsoluteFill style={{pointerEvents: 'none'}}>
    <AbsoluteFill
      style={{
        background: 'radial-gradient(ellipse at 50% 46%, rgba(0,0,0,0) 42%, rgba(0,0,0,0.52) 100%)',
      }}
    />
    <AbsoluteFill
      style={{
        background:
          'linear-gradient(180deg, rgba(4,4,5,0.55) 0%, rgba(4,4,5,0) 24%, rgba(4,4,5,0) 72%, rgba(4,4,5,0.6) 100%)',
      }}
    />
    <AbsoluteFill
      style={{
        background: 'linear-gradient(90deg, rgba(255,120,60,0.06), rgba(0,0,0,0) 42%, rgba(40,70,140,0.06))',
        mixBlendMode: 'soft-light',
      }}
    />
  </AbsoluteFill>
);

// ---------------------------------------------------------------------------
// Act 01 — Ignition (boot, reticle scanner, flash, "PRONTA.")
// ---------------------------------------------------------------------------
const Ignition: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[0];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const len = a.to - a.from;
  const t = up(local, 0, len);
  const boot = easeOutCubic(up(local, 0, 22));
  const ready = easeOutExpo(up(local, len - 24, len - 8));
  const scanY = lerp(14, 86, (t * 3) % 1);
  const reticleScale = lerp(1.25, 0.92, easeOutCubic(up(local, 0, len)));
  const inner: CSSProperties = {position: 'absolute', top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden'};

  return (
    <div style={inner}>
      <AbsoluteFill style={{background: 'radial-gradient(ellipse at 50% 52%, rgba(0,0,0,0) 30%, rgba(3,3,4,0.62) 100%)'}} />

      {/* reticle */}
      <AbsoluteFill style={{alignItems: 'center', justifyContent: 'center', opacity: 0.2 + 0.65 * boot}}>
        <div style={{transform: `scale(${reticleScale}) rotate(${local * 0.18}deg)`}}>
          <svg width={520} height={520} viewBox="0 0 520 520">
            <circle cx={260} cy={260} r={178} fill="none" stroke={C.bone} strokeOpacity={0.28} strokeWidth={1.5} strokeDasharray="4 10" />
            <circle cx={260} cy={260} r={122} fill="none" stroke={p.accent} strokeOpacity={0.55} strokeWidth={1.5} />
            <path d="M260 52 V118 M260 402 V468 M52 260 H118 M402 260 H468" stroke={C.bone} strokeOpacity={0.6} strokeWidth={1.5} />
            <path d="M260 214 V306 M214 260 H306" stroke={p.accent} strokeOpacity={0.9} strokeWidth={2} />
            {Array.from({length: 24}, (_, i) => {
              const ang = (i / 24) * Math.PI * 2;
              const r1 = 196;
              const r2 = i % 6 === 0 ? 214 : 206;
              return (
                <line
                  key={i}
                  x1={260 + Math.cos(ang) * r1}
                  y1={260 + Math.sin(ang) * r1}
                  x2={260 + Math.cos(ang) * r2}
                  y2={260 + Math.sin(ang) * r2}
                  stroke={C.bone}
                  strokeOpacity={0.45}
                  strokeWidth={1.5}
                />
              );
            })}
          </svg>
        </div>
      </AbsoluteFill>

      {/* horizontal scan line */}
      <div
        style={{
          position: 'absolute',
          left: '8%',
          right: '8%',
          top: `${scanY}%`,
          height: 2,
          background: `linear-gradient(90deg, transparent, ${p.accent} 22%, ${C.bone} 50%, ${p.accent} 78%, transparent)`,
          opacity: 0.55 * boot,
          boxShadow: `0 0 18px ${p.accent}`,
        }}
      />

      {/* corner brackets */}
      {[
        {top: 44, left: 64, borderTop: `2px solid ${C.boneFaint}`, borderLeft: `2px solid ${C.boneFaint}`},
        {top: 44, right: 64, borderTop: `2px solid ${C.boneFaint}`, borderRight: `2px solid ${C.boneFaint}`},
        {bottom: 44, left: 64, borderBottom: `2px solid ${C.boneFaint}`, borderLeft: `2px solid ${C.boneFaint}`},
        {bottom: 44, right: 64, borderBottom: `2px solid ${C.boneFaint}`, borderRight: `2px solid ${C.boneFaint}`},
      ].map((s, i) => (
        <div key={i} style={{position: 'absolute', width: 46, height: 46, opacity: boot, ...s}} />
      ))}

      {/* boot micro copy */}
      <div style={{position: 'absolute', left: 112, top: 86, opacity: boot, fontFamily: F.mono, letterSpacing: '0.24em'}}>
        <div style={{fontSize: 15, color: C.amber, fontWeight: 700}}>SYS · {p.acts[0].label}</div>
        <div style={{fontSize: 13, color: C.boneDim, marginTop: 10}}>BOOT SEQUENCE {pad(Math.round(t * 100), 3)}%</div>
        <div style={{fontSize: 13, color: C.boneDim, marginTop: 6}}>{p.kicker}</div>
      </div>
      <div style={{position: 'absolute', right: 112, top: 86, opacity: boot, textAlign: 'right', fontFamily: F.mono, fontSize: 13, letterSpacing: '0.24em', color: C.boneDim}}>
        TC {timecode(frame)}
      </div>

      {/* PRONTA */}
      <div style={{position: 'absolute', left: 0, right: 0, bottom: 92, display: 'flex', justifyContent: 'center'}}>
        <div
          style={{
            fontFamily: F.display,
            fontSize: 96,
            lineHeight: 1,
            color: C.bone,
            opacity: ready,
            letterSpacing: `${lerp(0.34, 0.12, ready)}em`,
            transform: `translateY(${(1 - ready) * 26}px)`,
            textShadow: '0 6px 40px rgba(0,0,0,0.75)',
          }}
        >
          PRONTA<span style={{color: p.accent}}>.</span>
        </div>
      </div>
    </div>
  );
};

// ---------------------------------------------------------------------------
// Act 02 — Reveal title
// ---------------------------------------------------------------------------
const RevealTitle: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[1];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const len = a.to - a.from;
  const tIn = easeOutExpo(up(local, 2, 36));
  const subIn = easeOutExpo(up(local, 24, 50));
  const specIn = easeOutExpo(up(local, 44, 70));
  const out = 1 - up(local, len - 12, len - 1);

  return (
    <AbsoluteFill style={{top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden'}}>
      <AbsoluteFill
        style={{
          background: 'radial-gradient(ellipse at 50% 36%, rgba(4,4,5,0.62) 0%, rgba(4,4,5,0.25) 46%, rgba(4,4,5,0) 74%)',
          opacity: out,
        }}
      />

      {/* title mask-reveal */}
      <div style={{position: 'absolute', top: 150, left: 0, right: 0, display: 'flex', justifyContent: 'center', opacity: out}}>
        <div style={{overflow: 'hidden', padding: '0 40px 14px'}}>
          <div
            style={{
              fontFamily: F.display,
              fontSize: 228,
              lineHeight: 0.94,
              color: C.bone,
              whiteSpace: 'nowrap',
              letterSpacing: `${lerp(0.12, 0.015, tIn)}em`,
              transform: `translateY(${(1 - tIn) * 105}%) scale(${lerp(0.96, 1, tIn)})`,
              textShadow: '0 14px 60px rgba(0,0,0,0.65)',
            }}
          >
            {p.title}
          </div>
        </div>
      </div>

      {/* subtitle */}
      <div
        style={{
          position: 'absolute',
          top: 468,
          left: 0,
          right: 0,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          gap: 28,
          opacity: subIn * out,
          transform: `translateY(${(1 - subIn) * 18}px)`,
        }}
      >
        <div style={{width: 120 * subIn, height: 1, background: C.amber, opacity: 0.7}} />
        <div style={{fontFamily: F.serif, fontStyle: 'italic', fontSize: 64, color: C.amberBright, lineHeight: 1}}>
          {p.subtitle}
        </div>
        <div style={{width: 120 * subIn, height: 1, background: C.amber, opacity: 0.7}} />
      </div>

      {/* spec strip */}
      <div
        style={{
          position: 'absolute',
          left: 140,
          right: 140,
          bottom: 86,
          display: 'flex',
          gap: 28,
          opacity: specIn * out,
          transform: `translateY(${(1 - specIn) * 22}px)`,
        }}
      >
        {p.specs.map((s, i) => (
          <div key={i} style={{flex: 1, borderTop: `1px solid ${C.line}`, paddingTop: 14}}>
            <div style={{fontFamily: F.mono, fontSize: 13, letterSpacing: '0.32em', color: C.amber, textTransform: 'uppercase'}}>
              {s.k}
            </div>
            <div style={{fontFamily: F.cond, fontSize: 34, fontWeight: 600, color: C.bone, marginTop: 4, letterSpacing: '0.02em'}}>
              {s.v}
            </div>
          </div>
        ))}
      </div>
    </AbsoluteFill>
  );
};

// ---------------------------------------------------------------------------
// Act 03 — Details (3 close-up beats with outline numbers + reticle)
// ---------------------------------------------------------------------------
const Details: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[2];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const len = a.to - a.from;
  const subLen = len / 3;
  const sub = Math.min(2, Math.floor(local / subLen));
  const sl = local - sub * subLen;
  const d = p.details[sub] ?? {index: pad(sub + 1), label: '', note: ''};
  const textIn = easeOutExpo(up(sl, 2, 14));
  const textOut = up(sl, subLen - 8, subLen - 1);
  const vis = 1 - textOut;
  const retIn = easeOutExpo(up(sl, 4, 18));
  const breathe = 1 + 0.015 * Math.sin(frame * 0.14);
  const rows = [p.specs[(sub * 2) % p.specs.length], p.specs[(sub * 2 + 1) % p.specs.length]].filter(Boolean);

  return (
    <AbsoluteFill style={{top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden', opacity: vis}}>
      {/* scrim kiri untuk legibility */}
      <AbsoluteFill style={{background: 'linear-gradient(90deg, rgba(4,4,5,0.86) 0%, rgba(4,4,5,0.52) 34%, rgba(4,4,5,0) 62%)'}} />

      {/* left block */}
      <div style={{position: 'absolute', left: 118, top: 96, width: 760}}>
        <div style={{display: 'flex', alignItems: 'center', gap: 16, fontFamily: F.mono, fontSize: 14, letterSpacing: '0.34em', color: C.amber, fontWeight: 700}}>
          <span style={{color: C.bone}}>{a.index}</span>
          <span style={{width: 44, height: 1, background: C.amber}} />
          <span>{a.label}</span>
        </div>

        <div
          style={{
            position: 'relative',
            marginTop: 24,
            height: 200,
            transform: `translateY(${(1 - textIn) * 36}px)`,
          }}
        >
          <div style={{fontFamily: F.mono, fontSize: 15, letterSpacing: '0.3em', color: C.amberBright, fontWeight: 500}}>
            {d.index} / 03
          </div>
          <div
            style={{
              fontFamily: F.display,
              fontSize: 176,
              lineHeight: 0.98,
              color: C.bone,
              letterSpacing: '0.01em',
              whiteSpace: 'nowrap',
              textShadow: '0 8px 34px rgba(0,0,0,0.6)',
              clipPath: `inset(0 ${(1 - textIn) * 100}% 0 0)`,
            }}
          >
            {d.label}
          </div>
        </div>

        <div
          style={{
            marginTop: 18,
            fontFamily: F.cond,
            fontSize: 30,
            fontWeight: 400,
            color: C.boneDim,
            lineHeight: 1.24,
            maxWidth: 620,
            opacity: up(sl, 10, 20),
            transform: `translateY(${(1 - up(sl, 10, 22)) * 14}px)`,
          }}
        >
          {d.note}
        </div>

        <div style={{marginTop: 34, width: 520, opacity: up(sl, 14, 26)}}>
          {rows.map((r, i) => (
            <div
              key={i}
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'baseline',
                borderTop: `1px solid ${C.line}`,
                padding: '12px 2px',
                transform: `translateY(${(1 - up(sl, 14 + i * 4, 24 + i * 4)) * 10}px)`,
                opacity: up(sl, 14 + i * 4, 24 + i * 4),
              }}
            >
              <span style={{fontFamily: F.mono, fontSize: 13, letterSpacing: '0.3em', color: C.boneDim, textTransform: 'uppercase'}}>{r.k}</span>
              <span style={{fontFamily: F.cond, fontSize: 30, fontWeight: 600, color: C.bone}}>{r.v}</span>
            </div>
          ))}
        </div>
      </div>

      {/* reticle kanan */}
      <div
        style={{
          position: 'absolute',
          left: '56%',
          top: '30%',
          width: '34%',
          height: '40%',
          opacity: retIn,
          transform: `scale(${breathe})`,
        }}
      >
        {[
          {top: 0, left: 0, borderTop: `2px solid ${C.bone}`, borderLeft: `2px solid ${C.bone}`},
          {top: 0, right: 0, borderTop: `2px solid ${C.bone}`, borderRight: `2px solid ${C.bone}`},
          {bottom: 0, left: 0, borderBottom: `2px solid ${C.bone}`, borderLeft: `2px solid ${C.bone}`},
          {bottom: 0, right: 0, borderBottom: `2px solid ${C.bone}`, borderRight: `2px solid ${C.bone}`},
        ].map((s, i) => (
          <div key={i} style={{position: 'absolute', width: 40, height: 40, opacity: 0.8, ...s}} />
        ))}
        <div style={{position: 'absolute', left: -1, top: '50%', width: 26, height: 2, background: p.accent}} />
        <div style={{position: 'absolute', right: -1, top: '50%', width: 26, height: 2, background: p.accent}} />
        <div style={{position: 'absolute', right: 4, bottom: -34, fontFamily: F.mono, fontSize: 12, letterSpacing: '0.3em', color: C.boneDim}}>
          FOCUS · {pad(sub + 1)}/03
        </div>
      </div>

      {/* beat ticks */}
      <div style={{position: 'absolute', left: 118, bottom: 56, display: 'flex', gap: 10}}>
        {[0, 1, 2].map((i) => (
          <div key={i} style={{width: 54, height: 3, background: i === sub ? C.amber : C.line}} />
        ))}
      </div>
    </AbsoluteFill>
  );
};

// ---------------------------------------------------------------------------
// Act 04 — Velocity (speed counter, arc gauge, gear/RPM, kinetic words, streaks)
// ---------------------------------------------------------------------------
const VelocityAct: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[3];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const len = a.to - a.from;
  const t = up(local, 0, len);
  const inT = easeOutExpo(up(local, 0, 14));
  const out = 1 - up(local, len - 10, len - 1);

  const speed = Math.round(330 * easeOutExpo(up(local, 10, len * 0.84)));
  const gear = speed < 40 ? 1 : speed < 90 ? 2 : speed < 150 ? 3 : speed < 210 ? 4 : speed < 270 ? 5 : 6;
  const rpm = clamp(0.2 + 0.8 * (((speed / 330) * 6.2) % 1));
  const rpmSegs = 22;
  const words = p.kineticWords.length ? p.kineticWords : [p.title];
  const slot = len / words.length;
  const wi = Math.min(words.length - 1, Math.floor(local / slot));
  const wl = local - wi * slot;
  const wIn = easeOutExpo(up(wl, 0, 7));
  const wOut = up(wl, slot - 5, slot - 1);

  const R = 170;
  const CX = 210;
  const CY = 196;
  const arc = `M ${CX - R} ${CY} A ${R} ${R} 0 0 1 ${CX + R} ${CY}`;

  return (
    <AbsoluteFill style={{top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden', opacity: out}}>
      {/* scrim kiri */}
      <AbsoluteFill style={{background: 'linear-gradient(90deg, rgba(4,4,5,0.84) 0%, rgba(4,4,5,0.5) 38%, rgba(4,4,5,0.05) 70%)'}} />

      {/* speed streaks */}
      {Array.from({length: 12}, (_, i) => {
        const yPct = 8 + rand(i * 3.1 + 1) * 84;
        const w = 180 + rand(i * 5.7 + 2) * 460;
        const x = ((rand(i * 9.3 + 3) * 2400 + local * (26 + rand(i * 2.2) * 44)) % 2400) - 300;
        const o = (0.14 + rand(i * 4.4) * 0.24) * (0.5 + 0.5 * Math.sin(t * Math.PI)) * inT;
        return (
          <div
            key={i}
            style={{
              position: 'absolute',
              top: `${yPct}%`,
              left: 0,
              width: w,
              height: i % 4 === 0 ? 2 : 1,
              transform: `translateX(${x}px)`,
              background: `linear-gradient(90deg, rgba(255,220,190,0), rgba(255,228,204,${o}) 55%, rgba(255,255,255,${o * 1.2}))`,
              filter: 'blur(0.4px)',
            }}
          />
        );
      })}

      {/* kinetic words */}
      <div style={{position: 'absolute', left: 112, top: 0, bottom: 0, width: 1000, display: 'flex', alignItems: 'center'}}>
        <div style={{overflow: 'hidden', padding: '10px 0'}}>
          <div
            style={{
              fontFamily: F.display,
              fontSize: 196,
              lineHeight: 0.98,
              color: C.bone,
              letterSpacing: '0.01em',
              whiteSpace: 'nowrap',
              transform: `translateY(${(1 - wIn) * 108 - wOut * 108}%) scale(${lerp(0.94, 1, wIn)})`,
              opacity: Math.min(up(wl, 0, 2), 1 - up(wl, slot - 3, slot - 1)),
              textShadow: '0 12px 50px rgba(0,0,0,0.65)',
            }}
          >
            {words[wi]}
          </div>
        </div>
        <div style={{position: 'absolute', left: 112, bottom: 118, width: 120, height: 3, background: p.accent, transform: `scaleX(${inT})`, transformOrigin: 'left'}} />
      </div>

      {/* speedo block */}
      <div
        style={{
          position: 'absolute',
          right: 116,
          top: 0,
          bottom: 0,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'flex-end',
          justifyContent: 'center',
          opacity: inT,
          transform: `translateY(${(1 - inT) * 24}px)`,
        }}
      >
        <svg width={420} height={220} viewBox="0 0 420 220" style={{overflow: 'visible'}}>
          {Array.from({length: 11}, (_, i) => {
            const ang = Math.PI + (i / 10) * Math.PI;
            const r1 = R + 12;
            const r2 = R + (i % 5 === 0 ? 26 : 20);
            return (
              <line
                key={i}
                x1={CX + Math.cos(ang) * r1}
                y1={CY + Math.sin(ang) * r1}
                x2={CX + Math.cos(ang) * r2}
                y2={CY + Math.sin(ang) * r2}
                stroke={C.bone}
                strokeOpacity={0.4}
                strokeWidth={1.5}
              />
            );
          })}
          <path d={arc} fill="none" stroke="rgba(243,236,226,0.16)" strokeWidth={6} strokeLinecap="round" />
          <path
            d={arc}
            fill="none"
            stroke={p.accent}
            strokeWidth={8}
            strokeLinecap="round"
            pathLength={100}
            strokeDasharray="100"
            strokeDashoffset={100 - 100 * (speed / 330)}
          />
          <text x={CX} y={CY - 44} textAnchor="middle" fill={C.boneDim} style={{fontFamily: F.mono, fontSize: 13, letterSpacing: '0.32em'}}>
            {p.acts[3].label}
          </text>
        </svg>

        <div style={{display: 'flex', alignItems: 'baseline', gap: 14, marginTop: -26}}>
          <div style={{fontFamily: F.display, fontSize: 176, lineHeight: 0.9, color: C.bone, fontVariantNumeric: 'tabular-nums', textShadow: '0 10px 40px rgba(0,0,0,0.6)'}}>
            {pad(speed, 3)}
          </div>
          <div style={{fontFamily: F.cond, fontSize: 36, fontWeight: 500, color: C.amber, letterSpacing: '0.06em'}}>km/h</div>
        </div>

        <div style={{display: 'flex', alignItems: 'center', gap: 18, marginTop: 18}}>
          <div style={{fontFamily: F.mono, fontSize: 15, letterSpacing: '0.26em', color: C.boneDim}}>
            MARCA <span style={{color: C.bone, fontWeight: 700}}>0{gear}</span>
          </div>
          <div style={{display: 'flex', gap: 3}}>
            {Array.from({length: rpmSegs}, (_, i) => {
              const on = i / rpmSegs < rpm;
              return (
                <div
                  key={i}
                  style={{
                    width: 8,
                    height: 14,
                    background: on ? (i > rpmSegs * 0.78 ? p.accent : C.amber) : 'rgba(243,236,226,0.14)',
                    transform: 'skewX(-12deg)',
                  }}
                />
              );
            })}
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};

// ---------------------------------------------------------------------------
// Act 05 — Emotion (serif quote over a darkened, calmer plate)
// ---------------------------------------------------------------------------
const EmotionAct: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[4];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const len = a.to - a.from;
  const veil = Math.min(easeOutCubic(up(local, 0, 18)), 1 - up(local, len - 16, len - 1));
  const lines = (() => {
    const words = p.quote.trim().split(/\s+/);
    const mid = Math.ceil(words.length / 2);
    return [words.slice(0, mid).join(' '), words.slice(mid).join(' ')].filter(Boolean);
  })();
  const l1 = easeOutExpo(up(local, 8, 30));
  const l2 = easeOutExpo(up(local, 18, 42));
  const by = easeOutCubic(up(local, 34, 52));

  return (
    <AbsoluteFill style={{top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden'}}>
      <AbsoluteFill style={{background: 'rgba(4,4,5,0.52)', opacity: veil}} />
      <AbsoluteFill
        style={{
          background: 'radial-gradient(ellipse at 50% 44%, rgba(234,164,94,0.24) 0%, rgba(234,164,94,0.06) 34%, rgba(4,4,5,0) 62%)',
          opacity: veil,
        }}
      />
      <AbsoluteFill style={{alignItems: 'center', justifyContent: 'center', flexDirection: 'column', padding: '0 140px'}}>
        <div style={{fontFamily: F.mono, fontSize: 14, letterSpacing: '0.42em', color: C.amber, fontWeight: 700, opacity: by, marginBottom: 26}}>
          {p.acts[4].index} · {p.acts[4].label}
        </div>
        {lines.map((line, i) => {
          const t = i === 0 ? l1 : l2;
          return (
            <div key={i} style={{overflow: 'hidden', padding: '0 10px 6px'}}>
              <div
                style={{
                  fontFamily: F.serif,
                  fontStyle: 'italic',
                  fontWeight: 500,
                  fontSize: 108,
                  lineHeight: 1.08,
                  color: '#fff7ea',
                  textAlign: 'center',
                  whiteSpace: 'nowrap',
                  opacity: t * veil,
                  transform: `translateY(${(1 - t) * 60}px)`,
                  textShadow: '0 6px 34px rgba(0,0,0,0.85), 0 0 60px rgba(234,164,94,0.22)',
                }}
              >
                {line}
              </div>
            </div>
          );
        })}
        <div style={{display: 'flex', alignItems: 'center', gap: 18, marginTop: 34, opacity: by * veil}}>
          <div style={{width: 64, height: 1, background: C.amber}} />
          <div style={{fontFamily: F.mono, fontSize: 15, letterSpacing: '0.34em', color: C.amberBright}}>
            {p.title} — {p.subtitle}
          </div>
          <div style={{width: 64, height: 1, background: C.amber}} />
        </div>
      </AbsoluteFill>
    </AbsoluteFill>
  );
};

// ---------------------------------------------------------------------------
// Act 06 — End card (title block left, subject right, fade to black)
// ---------------------------------------------------------------------------
const EndCard: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const a = p.acts[5];
  if (!a || frame < a.from || frame > a.to) return null;
  const local = frame - a.from;
  const t = easeOutExpo(up(local, 2, 28));
  const t2 = easeOutExpo(up(local, 16, 44));
  const t3 = easeOutExpo(up(local, 28, 56));
  const drift = 0.012 * Math.sin(frame * 0.03);

  return (
    <AbsoluteFill style={{top: p.bar, bottom: p.bar, left: 0, right: 0, overflow: 'hidden'}}>
      <AbsoluteFill style={{background: 'linear-gradient(90deg, rgba(4,4,5,0.9) 0%, rgba(4,4,5,0.66) 36%, rgba(4,4,5,0.08) 66%, rgba(4,4,5,0) 100%)'}} />

      {/* left text block */}
      <div style={{position: 'absolute', left: 116, top: 74, width: 880}}>
        <div style={{fontFamily: F.mono, fontSize: 14, letterSpacing: '0.4em', color: C.amber, fontWeight: 700, opacity: t, transform: `translateY(${(1 - t) * 16}px)`}}>
          {p.kicker}
        </div>
        <div style={{overflow: 'hidden', marginTop: 14, paddingBottom: 8}}>
          <div
            style={{
              fontFamily: F.display,
              fontSize: 156,
              lineHeight: 0.92,
              color: C.bone,
              letterSpacing: '0.012em',
              transform: `translateY(${(1 - t) * 104}%)`,
              textShadow: '0 10px 44px rgba(0,0,0,0.65)',
            }}
          >
            {p.title}
          </div>
        </div>
        <div style={{fontFamily: F.serif, fontStyle: 'italic', fontSize: 50, color: C.amberBright, marginTop: 4, opacity: t2, transform: `translateY(${(1 - t2) * 16}px)`}}>
          {p.subtitle}
        </div>

        <div style={{height: 1, background: C.line, marginTop: 34, width: 620 * t2}} />

        <div style={{display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '18px 44px', marginTop: 28, width: 680}}>
          {p.specs.slice(0, 4).map((s, i) => {
            const st = easeOutExpo(up(local, 24 + i * 5, 44 + i * 5));
            return (
              <div key={i} style={{borderTop: `1px solid ${C.line}`, paddingTop: 10, opacity: st, transform: `translateY(${(1 - st) * 12}px)`}}>
                <div style={{fontFamily: F.mono, fontSize: 12, letterSpacing: '0.3em', color: C.boneDim, textTransform: 'uppercase'}}>{s.k}</div>
                <div style={{fontFamily: F.cond, fontSize: 34, fontWeight: 600, color: C.bone, marginTop: 2}}>{s.v}</div>
              </div>
            );
          })}
        </div>

        <div style={{marginTop: 36, fontFamily: F.mono, fontSize: 13, letterSpacing: '0.26em', color: C.boneDim, opacity: t3}}>
          THREE.JS × REMOTION · 30 FPS · 2.39:1 · {p.totalFrames} FRAMES
        </div>
      </div>

      {/* subject reticle kanan */}
      <div style={{position: 'absolute', left: '60%', top: '27%', width: '29%', height: '42%', opacity: t2 * 0.9, transform: `scale(${1 + drift})`}}>
        {[
          {top: 0, left: 0, borderTop: `2px solid ${C.amber}`, borderLeft: `2px solid ${C.amber}`},
          {top: 0, right: 0, borderTop: `2px solid ${C.amber}`, borderRight: `2px solid ${C.amber}`},
          {bottom: 0, left: 0, borderBottom: `2px solid ${C.amber}`, borderLeft: `2px solid ${C.amber}`},
          {bottom: 0, right: 0, borderBottom: `2px solid ${C.amber}`, borderRight: `2px solid ${C.amber}`},
        ].map((s, i) => (
          <div key={i} style={{position: 'absolute', width: 38, height: 38, opacity: 0.85, ...s}} />
        ))}
        <div style={{position: 'absolute', right: 2, top: -34, fontFamily: F.mono, fontSize: 12, letterSpacing: '0.3em', color: C.amberBright}}>
          {p.acts[5].index} · {p.acts[5].label}
        </div>
      </div>
    </AbsoluteFill>
  );
};

// ---------------------------------------------------------------------------
// Chrome: flashes, sweeps, letterbox + HUD, grain, final fade
// ---------------------------------------------------------------------------
const picture: (bar: number) => CSSProperties = (bar) => ({
  position: 'absolute',
  top: bar,
  bottom: bar,
  left: 0,
  right: 0,
  overflow: 'hidden',
  pointerEvents: 'none',
});

const Flashes: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const opacities = [0.92, 0.62, 0.38, 0.2, 0.09, 0.03];
  let best = -1;
  for (const ff of p.flashFrames) {
    const d = frame - ff;
    if (d >= 0 && d < opacities.length) best = d;
  }
  if (best < 0) return null;
  const o = opacities[best];
  const lineW = 36 + 64 * Math.min(1, best / 2);
  return (
    <div style={picture(p.bar)}>
      <AbsoluteFill
        style={{
          background: `radial-gradient(ellipse at 50% 48%, rgba(255,246,232,${o}) 0%, rgba(255,186,128,${o * 0.72}) 36%, rgba(255,120,60,0) 72%)`,
        }}
      />
      <div
        style={{
          position: 'absolute',
          left: `${50 - lineW / 2}%`,
          top: '50%',
          width: `${lineW}%`,
          height: 2 + (1 - best / 5) * 3,
          transform: 'translateY(-50%)',
          background: `linear-gradient(90deg, rgba(255,236,214,0), rgba(255,244,228,${Math.min(1, o * 1.15)}) 50%, rgba(255,236,214,0))`,
          filter: 'blur(0.6px)',
        }}
      />
    </div>
  );
};

const Sweeps: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  for (const cf of p.cutFrames) {
    const d = frame - cf;
    if (d < 0 || d >= 14) continue;
    const t = d / 14;
    const x = lerp(-70, 190, easeInOutCubic(t));
    return (
      <div style={picture(p.bar)}>
        <div
          style={{
            position: 'absolute',
            top: '-10%',
            bottom: '-10%',
            left: 0,
            width: '56%',
            transform: `translateX(${x}%) skewX(-18deg)`,
            background:
              'linear-gradient(90deg, rgba(255,170,110,0) 0%, rgba(255,188,136,0.36) 42%, rgba(255,238,216,0.82) 50%, rgba(255,188,136,0.36) 58%, rgba(255,170,110,0) 100%)',
            opacity: Math.sin(Math.PI * t) * 0.9,
            mixBlendMode: 'screen',
          }}
        />
      </div>
    );
  }
  return null;
};

const LetterboxHud: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const act = p.acts.find((a) => frame >= a.from && frame <= a.to) ?? p.acts[p.acts.length - 1];
  const pct = clamp(frame / Math.max(1, p.totalFrames - 1));
  const micro: CSSProperties = {fontFamily: F.mono, fontSize: 13, letterSpacing: '0.3em', color: C.boneDim, whiteSpace: 'nowrap'};

  return (
    <>
      <div style={{position: 'absolute', top: 0, left: 0, right: 0, height: p.bar, background: C.ink}} />
      <div style={{position: 'absolute', bottom: 0, left: 0, right: 0, height: p.bar, background: C.ink}} />

      {/* top HUD */}
      <div style={{position: 'absolute', top: 0, left: 0, right: 0, height: p.bar, display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '0 44px'}}>
        <div style={{display: 'flex', alignItems: 'center', gap: 14}}>
          <div style={{width: 8, height: 8, background: p.accent}} />
          <div style={{fontFamily: F.cond, fontWeight: 600, fontSize: 20, letterSpacing: '0.34em', color: C.bone}}>{p.title}</div>
        </div>
        <div style={{...micro, color: C.bone}}>
          {act ? `${act.index} / ${act.label}` : ''}
        </div>
      </div>

      {/* bottom HUD */}
      <div style={{position: 'absolute', bottom: 0, left: 0, right: 0, height: p.bar, display: 'flex', alignItems: 'center', gap: 26, padding: '0 44px'}}>
        <div style={{...micro, minWidth: 150}}>TC {timecode(frame)}</div>
        <div style={{flex: 1, height: 2, background: 'rgba(243,236,226,0.14)', position: 'relative'}}>
          <div style={{position: 'absolute', left: 0, top: 0, bottom: 0, width: `${pct * 100}%`, background: p.accent}} />
        </div>
        <div style={{...micro, minWidth: 170, textAlign: 'right'}}>
          FRAME {pad(frame, 4)} / {pad(p.totalFrames, 4)}
        </div>
      </div>
    </>
  );
};

const Grain: React.FC<{frame: number}> = ({frame}) => {
  const k = ((frame % 6) + 6) % 6;
  const dx = (rand(frame * 1.37 + 4) - 0.5) * 26;
  const dy = (rand(frame * 2.91 + 5) - 0.5) * 26;
  return (
    <AbsoluteFill style={{pointerEvents: 'none', overflow: 'hidden'}}>
      <Img
        src={staticFile(`textures/grain-${k}.png`)}
        style={{
          position: 'absolute',
          left: -40,
          top: -40,
          width: 'calc(100% + 80px)',
          height: 'calc(100% + 80px)',
          objectFit: 'cover',
          opacity: 0.22,
          mixBlendMode: 'overlay',
          transform: `translate(${dx}px, ${dy}px)`,
        }}
      />
    </AbsoluteFill>
  );
};

const FinalFade: React.FC<{frame: number; p: CinematicFilmProps}> = ({frame, p}) => {
  const o = easeInOutCubic(up(frame, p.fadeOutFrom, p.totalFrames - 1));
  if (o <= 0) return null;
  return <AbsoluteFill style={{background: '#000', opacity: o}} />;
};

// ---------------------------------------------------------------------------
// Composition
// ---------------------------------------------------------------------------
export const CinematicFilm: React.FC<CinematicFilmProps> = (p) => {
  const frame = useCurrentFrame();
  useFilmFonts();

  return (
    <AbsoluteFill style={{background: '#040404', overflow: 'hidden'}}>
      <Plate frame={frame} p={p} />
      <Grade />

      <Ignition frame={frame} p={p} />
      <RevealTitle frame={frame} p={p} />
      <Details frame={frame} p={p} />
      <VelocityAct frame={frame} p={p} />
      <EmotionAct frame={frame} p={p} />
      <EndCard frame={frame} p={p} />

      <Flashes frame={frame} p={p} />
      <Sweeps frame={frame} p={p} />
      <LetterboxHud frame={frame} p={p} />
      <Grain frame={frame} />
      <FinalFade frame={frame} p={p} />

      {p.audioSrc ? <Audio src={staticFile(p.audioSrc)} /> : null}
    </AbsoluteFill>
  );
};
