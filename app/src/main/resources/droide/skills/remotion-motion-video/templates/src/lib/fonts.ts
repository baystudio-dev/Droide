import {useEffect, useState} from 'react';
import {cancelRender, continueRender, delayRender, staticFile} from 'remotion';

/**
 * Local fonts only (no network at render time). Files are copied to public/fonts by
 * `npm run fonts` (scripts/copy-fonts.mjs) from @fontsource packages (SIL OFL).
 * Rendering waits until every face is loaded, so no frame shows a fallback font,
 * and text measured with fitText()/measureText() uses the real metrics.
 */
const FACES: {family: string; file: string; weight: string}[] = [
  {family: 'Inter', file: 'inter-400.woff2', weight: '400'},
  {family: 'Inter', file: 'inter-600.woff2', weight: '600'},
  {family: 'Inter', file: 'inter-800.woff2', weight: '800'},
  {family: 'Inter', file: 'inter-900.woff2', weight: '900'},
  {family: 'JetBrains Mono', file: 'jetbrains-mono-400.woff2', weight: '400'},
  {family: 'JetBrains Mono', file: 'jetbrains-mono-700.woff2', weight: '700'},
  {family: 'Anton', file: 'anton-400.woff2', weight: '400'},
];

let promise: Promise<void> | null = null;
let ready = false;

const load = () => {
  if (!promise) {
    promise = Promise.all(
      FACES.map(async (f) => {
        const face = new FontFace(f.family, `url(${staticFile(`fonts/${f.file}`)}) format('woff2')`, {weight: f.weight});
        await face.load();
        document.fonts.add(face);
      }),
    ).then(() => {
      ready = true;
    });
  }
  return promise;
};

/** Call once at module level (Root.tsx). Blocks rendering until fonts are in. */
export const loadFonts = () => {
  if (typeof document === 'undefined') return;
  const handle = delayRender('Loading local fonts');
  load()
    .then(() => continueRender(handle))
    .catch((err) => cancelRender(err));
};

/**
 * For components that MEASURE text. Returns false on the first render, true after fonts
 * are loaded, and holds the frame until that second render has happened.
 */
export const useFontsReady = () => {
  const [ok, setOk] = useState(ready);
  const [handle] = useState(() => (ready ? null : delayRender('Waiting for fonts before measuring text')));
  useEffect(() => {
    if (!ok) {
      load()
        .then(() => setOk(true))
        .catch((err) => cancelRender(err));
    } else if (handle !== null) {
      continueRender(handle);
    }
  }, [ok, handle]);
  return ok;
};
