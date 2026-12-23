// Local bake server: receives WebGL frames rendered by Droide's on-device browser
// (which has working GPU WebGL) and serves the Three.js baking bundle.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const framesDir = path.resolve(root, process.env.FRAMES_DIR || path.join('public', 'frames'));
fs.mkdirSync(framesDir, {recursive: true});

const state = {total: 3, received: 0, frames: [], startedAt: Date.now(), done: false, log: []};

const mime = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.json': 'application/json',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.glb': 'model/gltf-binary',
  '.wasm': 'application/wasm',
  '.css': 'text/css; charset=utf-8',
};

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost');
    if (req.method === 'POST' && url.pathname === '/frame') {
      const i = Number(url.searchParams.get('i'));
      const body = await readBody(req);
      const name = `frame-${String(i).padStart(4, '0')}.${url.searchParams.get('ext') || 'jpg'}`;
      fs.writeFileSync(path.join(framesDir, name), body);
      state.received += 1;
      state.frames.push({i, bytes: body.length});
      console.log(`[frame] ${name} ${(body.length / 1024).toFixed(0)}KB (${state.received}/${state.total})`);
      res.writeHead(200, {'content-type': 'application/json'});
      res.end(JSON.stringify({ok: true, received: state.received}));
      return;
    }
    if (req.method === 'POST' && url.pathname === '/log') {
      const body = (await readBody(req)).toString();
      state.log.push(body);
      console.log(`[page] ${body}`);
      res.writeHead(200, {'content-type': 'application/json'});
      res.end('{"ok":true}');
      return;
    }
    if (req.method === 'POST' && url.pathname === '/done') {
      const body = (await readBody(req)).toString();
      let parsed;
      try { parsed = JSON.parse(body); } catch { parsed = {}; }
      state.done = true;
      if (parsed.total) state.total = parsed.total;
      console.log(`[done] ${JSON.stringify(parsed)}`);
      res.writeHead(200, {'content-type': 'application/json'});
      res.end('{"ok":true}');
      return;
    }
    if (req.method === 'POST' && url.pathname === '/reset') {
      const body = JSON.parse((await readBody(req)).toString() || '{}');
      state.total = body.total || 0;
      state.received = 0;
      state.frames = [];
      state.startedAt = Date.now();
      state.done = false;
      state.log = [];
      if (body.clean) for (const f of fs.readdirSync(framesDir)) fs.unlinkSync(path.join(framesDir, f));
      res.writeHead(200, {'content-type': 'application/json'});
      res.end('{"ok":true}');
      return;
    }
    if (req.method === 'GET' && url.pathname === '/status') {
      res.writeHead(200, {'content-type': 'application/json'});
      res.end(JSON.stringify({...state, frames: state.frames.slice(-6)}));
      return;
    }
    // Static: /bake.js and /bake.html from bake/dist, /models and /draco from public
    let rel = decodeURIComponent(url.pathname);
    if (rel === '/' || rel === '/bake.html') rel = '/bake.html';
    let filePath;
    if (rel === '/bake.js' || rel === '/bake.html' || rel.startsWith('/bake/')) {
      filePath = path.join(root, 'bake', 'dist', rel.replace(/^\/bake\//, ''));
      if (rel === '/bake.html') filePath = path.join(root, 'bake', 'dist', 'index.html');
    } else {
      filePath = path.join(root, 'public', rel);
    }
    if (!filePath.startsWith(root) || !fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
      console.log(`[404] ${rel}`);
      res.writeHead(404);
      res.end('not found: ' + rel);
      return;
    }
    console.log(`[static] ${rel}`);
    res.writeHead(200, {
      'content-type': mime[path.extname(filePath)] || 'application/octet-stream',
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
    });
    fs.createReadStream(filePath).pipe(res);
  } catch (err) {
    console.error(err);
    res.writeHead(500);
    res.end(String(err));
  }
});

const port = Number(process.env.PORT || 8130);
server.listen(port, '0.0.0.0', () => console.log(`Bake server on http://127.0.0.1:${port}`));
