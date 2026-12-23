// Generates deterministic film-grain overlay textures (PNG) without any image deps.
// Usage: node scripts/make-textures.mjs public/textures
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const outDir = path.resolve(process.argv[2] || 'public/textures');
fs.mkdirSync(outDir, {recursive: true});

const crcTable = new Uint32Array(256);
for (let n = 0; n < 256; n++) {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  crcTable[n] = c >>> 0;
}
const crc32 = (buf) => {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = crcTable[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
};
const chunk = (type, data) => {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const t = Buffer.from(type, 'ascii');
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([t, data])), 0);
  return Buffer.concat([len, t, data, crc]);
};
function writePng(file, w, h, rgb) {
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 2; // RGB
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;
  const stride = w * 3;
  const raw = Buffer.alloc((stride + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (stride + 1)] = 0;
    rgb.copy(raw, y * (stride + 1) + 1, y * stride, (y + 1) * stride);
  }
  const idat = zlib.deflateSync(raw, {level: 9});
  fs.writeFileSync(file, Buffer.concat([sig, chunk('IHDR', ihdr), chunk('IDAT', idat), chunk('IEND', Buffer.alloc(0))]));
}

const W = 720;
const H = 405;
let seed = 0x1234abcd;
const rnd = () => {
  seed ^= seed << 13;
  seed ^= seed >>> 17;
  seed ^= seed << 5;
  return (seed >>> 0) / 4294967296;
};
for (let k = 0; k < 6; k++) {
  const buf = Buffer.alloc(W * H * 3);
  for (let y = 0; y < H; y++) {
    for (let x = 0; x < W; x++) {
      // gaussian-ish luma noise centered at 128
      const g = (rnd() + rnd() + rnd() + rnd() - 2) * 46;
      // occasional bright dust specks
      const dust = rnd() > 0.9993 ? (rnd() * 90 + 40) : 0;
      const v = Math.max(0, Math.min(255, Math.round(128 + g + dust)));
      const i = (y * W + x) * 3;
      buf[i] = Math.min(255, v + Math.round((rnd() - 0.5) * 8));
      buf[i + 1] = v;
      buf[i + 2] = Math.max(0, v - Math.round((rnd() - 0.5) * 10));
    }
  }
  const f = path.join(outDir, `grain-${k}.png`);
  writePng(f, W, H, buf);
  console.log(`wrote ${path.relative(process.cwd(), f)} ${(fs.statSync(f).size / 1024).toFixed(0)}KB`);
}
