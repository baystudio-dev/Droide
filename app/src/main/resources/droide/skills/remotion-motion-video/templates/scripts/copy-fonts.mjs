#!/usr/bin/env node
// copy-fonts.mjs — copy the woff2 files used by src/lib/fonts.ts from @fontsource into public/fonts.
// All three families are SIL Open Font License 1.1 (free for video, keep the license with the project).
import fs from 'node:fs';
import path from 'node:path';

const map = [
  ['@fontsource/inter/files/inter-latin-400-normal.woff2', 'inter-400.woff2'],
  ['@fontsource/inter/files/inter-latin-600-normal.woff2', 'inter-600.woff2'],
  ['@fontsource/inter/files/inter-latin-800-normal.woff2', 'inter-800.woff2'],
  ['@fontsource/inter/files/inter-latin-900-normal.woff2', 'inter-900.woff2'],
  ['@fontsource/jetbrains-mono/files/jetbrains-mono-latin-400-normal.woff2', 'jetbrains-mono-400.woff2'],
  ['@fontsource/jetbrains-mono/files/jetbrains-mono-latin-700-normal.woff2', 'jetbrains-mono-700.woff2'],
  ['@fontsource/anton/files/anton-latin-400-normal.woff2', 'anton-400.woff2'],
];
const dest = path.resolve('public/fonts');
fs.mkdirSync(dest, {recursive: true});
let missing = 0;
for (const [from, to] of map) {
  const src = path.resolve('node_modules', from);
  if (!fs.existsSync(src)) {
    console.error(`missing ${src} (npm install first, with the user's permission)`);
    missing++;
    continue;
  }
  fs.copyFileSync(src, path.join(dest, to));
}
console.log(missing ? `${missing} font file(s) missing` : `copied ${map.length} fonts → public/fonts`);
process.exit(missing ? 1 : 0);
