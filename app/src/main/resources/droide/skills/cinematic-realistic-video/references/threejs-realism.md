# Scene Three.js realistis: resep teknis lengkap

Semua kode di bawah untuk **bake page** (`bake/index.ts`) yang dirender di browser on-device Droide (GPU WebGL), bukan di Chrome Linux.

## 1. Renderer & color pipeline

```ts
const renderer = new THREE.WebGLRenderer({
  canvas, antialias: true, alpha: false,
  powerPreference: 'high-performance', preserveDrawingBuffer: true,
});
renderer.setPixelRatio(1);
renderer.setSize(OUT_W, OUT_H, false);
renderer.toneMapping = THREE.ACESFilmicToneMapping;
renderer.toneMappingExposure = 1.05;
renderer.outputColorSpace = THREE.SRGBColorSpace;
renderer.shadowMap.enabled = true;
renderer.shadowMap.type = THREE.PCFSoftShadowMap;
```

- `preserveDrawingBuffer: true` wajib agar `canvas.toBlob()` dapat gambar.
- Tone mapping ACES + exposure 1.0–1.1. Jangan pakai `NoToneMapping` (terlihat flat/plastik).
- Semua warna ditulis sRGB di material; tekstur `colorSpace`:
  - `map`, `emissiveMap` → `THREE.SRGBColorSpace`
  - `normalMap`, `roughnessMap`, `metalnessMap`, `aoMap`, `displacementMap` → `THREE.NoColorSpace` (linear)
- Kamera: `PerspectiveCamera(31, OUT_W / OUT_H, 0.1, 140)` — FOV 26–38 untuk kesan sinematik.

## 2. Environment map (PMREM) — kunci refleksi realistis

Buat “studio” mini berisi panel-panel HDR terang (nilai warna > 1), lalu prefilter dengan `PMREMGenerator`.

```ts
const pmrem = new THREE.PMREMGenerator(renderer);
pmrem.compileEquirectangularShader();

const envScene = new THREE.Scene();
envScene.background = new THREE.Color(0x060608);
const addPanel = (hex: number, intensity: number, w: number, h: number, x: number, y: number, z: number, rx = 0, ry = 0) => {
  const mat = new THREE.MeshBasicMaterial({color: new THREE.Color(hex).multiplyScalar(intensity), side: THREE.DoubleSide});
  const mesh = new THREE.Mesh(new THREE.PlaneGeometry(w, h), mat);
  mesh.position.set(x, y, z); mesh.rotation.set(rx, ry, 0);
  envScene.add(mesh);
};
// softbox utama (atas), strip samping (rim), panel hangat & dingin, orb specular kecil
addPanel(0xfff3e2, 22, 10, 5, 0, 9, 0, Math.PI / 2);          // langit-langit
addPanel(0xffd6ad, 14, 2.2, 9, -8, 3.5, 0, 0, Math.PI / 2);   // strip kiri hangat
addPanel(0xbfd4ff, 9, 2.5, 8, 8, 3.5, 0, 0, -Math.PI / 2);    // strip kanan dingin
addPanel(0xff5a2a, 4, 12, 1.2, 0, 1.2, -9);                    // horizon hangat
const orb = new THREE.Mesh(new THREE.SphereGeometry(0.18, 16, 12), new THREE.MeshBasicMaterial({color: new THREE.Color(0xffffff).multiplyScalar(45)}));
orb.position.set(4.5, 5.5, -3.5); envScene.add(orb);

const envRT = pmrem.fromScene(envScene, 0.04);
scene.environment = envRT.texture;
scene.environmentIntensity = 0.95; // three r163+
pmrem.dispose();
```

- Panel dengan `multiplyScalar(8–24)` menghasilkan highlight memanjang di cat/chrome.
- Refleksi realisme juga dibantu 2–6 **orb specular** kecil untuk glint.
- Background scene tetap gelap (`scene.background = new THREE.Color(0x050506)`), bukan env map — biar plate punya kedalaman.

## 3. Rig cahaya (contoh terbukti)

```ts
scene.add(new THREE.HemisphereLight(0xbfd0ff, 0x1a0705, 0.22));

const key = new THREE.DirectionalLight(0xfff0dd, 2.2);
key.position.set(4.2, 6.4, -3.8);
key.castShadow = true;
key.shadow.mapSize.set(2048, 2048);
key.shadow.camera.left = -6; key.shadow.camera.right = 6;
key.shadow.camera.top = 6; key.shadow.camera.bottom = -6;
key.shadow.camera.near = 0.5; key.shadow.camera.far = 25;
key.shadow.bias = -0.0004; key.shadow.normalBias = 0.02;
scene.add(key);

const rim = new THREE.DirectionalLight(0xffd2a8, 2.4); rim.position.set(-5, 4.2, 4); scene.add(rim);
const cool = new THREE.DirectionalLight(0x9fc0ff, 0.9); cool.position.set(2, 3, 6); scene.add(cool);
```

- Arahkan key dari atas-depan-samping (azimuth 30–60°), rim dari belakang untuk memisahkan siluet.
- `SpotLight` untuk lampu praktis: intensitas 40–120, `angle` 0.35–0.6, `penumbra` 0.7, `decay` 2, `distance` 20–30.
- Semua lampu di-animasikan di `director.ts` lewat state (`keyIntensity`, `rim`, `headSpot`, `halo`, `exposure`) per frame.
- Jangan lebih dari 1 lampu shadow-casting; sisanya tanpa shadow.

## 4. Material realistis (Three.js r187)

| Material | Parameter kunci |
| --- | --- |
| Car paint / lacquer | `MeshPhysicalMaterial`: `metalness 0.45–0.6`, `roughness 0.24–0.32`, `clearcoat 1`, `clearcoatRoughness 0.04–0.08`, `envMapIntensity 1.1–1.3` |
| Glass | `MeshPhysicalMaterial`: `transmission 1`, `roughness 0.02–0.05`, `ior 1.5`, `thickness 0.015`, `transparent true`, `envMapIntensity 1.4` |
| Chrome / alloy | `metalness 1`, `roughness 0.06–0.14`, `color 0xffffff` atau abu terang |
| Brushed metal | `metalness 1`, `roughness 0.28–0.4`, roughnessMap noise halus |
| Rubber / tire | `color 0x0a0a0b`, `roughness 0.9`, `metalness 0` |
| Leather / alcantara | `roughness 0.65–0.85`, bump/normal halus, `sheen` 0.3 untuk kain |
| Carbon fiber | `color 0x090a0b`, normal map tenunan, `roughness 0.32`, `clearcoat 1` |
| Emissive lamp | `MeshStandardMaterial` hitam + `emissive` aksen, `emissiveIntensity 2–6`, `toneMapped true` |
| LED strip | `MeshBasicMaterial` dengan warna > 1 (bisa `toneMapped false`) + glow sprite |

Material override di loader: cari berdasarkan nama material (`/paint/i`, `/glass/i`, `/tire/i`, `/light|led|head|tail/i`), lalu ganti/ubah propertinya. Pastikan `envMapIntensity` diset (default 1).

Tekstur prosedural via canvas (tanpa file):

```ts
function canvasTexture(w: number, h: number, draw: (c: CanvasRenderingContext2D) => void, srgb = true) {
  const cv = document.createElement('canvas'); cv.width = w; cv.height = h;
  draw(cv.getContext('2d')!);
  const tex = new THREE.CanvasTexture(cv);
  tex.colorSpace = srgb ? THREE.SRGBColorSpace : THREE.NoColorSpace;
  tex.anisotropy = renderer.capabilities.getMaxAnisotropy();
  return tex;
}
```

## 5. Lantai reflektif + kontak

Opsi 1 — **Reflector planar** (paling realistis):

```ts
import {Reflector} from 'three/addons/objects/Reflector.js';
const floor = new Reflector(new THREE.PlaneGeometry(90, 90), {
  clipBias: 0.003, textureWidth: 1280, textureHeight: 720,
  color: new THREE.Color(0x06070a), multisample: 2,
  shader: { /* uniforms: color, tDiffuse, textureMatrix, + uStrength, uPoolColor, uPoolIntensity */ },
});
floor.rotation.x = -Math.PI / 2;
scene.add(floor);
```

- Custom shader (lihat `templates`/contoh `car-motion/src/three/studio.ts`): blur sampel `tDiffuse` (beberapa tap), campur dengan warna lantai, tambahkan gloss gradient, pool cahaya (`uPoolColor`) dan fade jarak.
- Opsi 2 (murah): plane `MeshPhysicalMaterial({metalness:0.85, roughness:0.18, color:0x050506})` + envMap — cukup jika tidak butuh bayangan cermin objek.
- **Contact shadow**: plane hitam dengan tekstur radial gradient alpha di bawah objek, `depthWrite:false`, `polygonOffset`.

## 6. Atmosfer: haze, volumetrik, debu, pilar

- `scene.fog = new THREE.FogExp2(0x070605, 0.018)` tipis; naikkan saat ingin mood berkabut.
- **Volumetric cone**: `ConeGeometry(radius, height, 32, 1, true)` dengan `ShaderMaterial` additive: alpha = `pow(1 - vUv.y, 2.2) * edgeFade * uIntensity`, `depthWrite:false`, `side:DoubleSide`, `blending:AdditiveBlending`.
- **Haze band**: plane besar dengan gradient alpha additive di belakang objek.
- **Dust**: `BufferGeometry` 150–300 titik dalam volume; `PointsMaterial` dengan sprite radial kecil, additive, opacity 0.3–0.6, ukuran 0.015–0.04; animasi `y += speed`, wrap.
- **Pilar tipis**: box/plane sempit tinggi dengan `MeshBasicMaterial` warna hangat gelap (`0x2a1a12`–`0x5a3a28`) atau emissive strip vertikal + sedikit glow.
- **Speed streaks** (babak velocity): plane tipis horizontal memanjang dengan gradient putih→transparan, additive, posisi x bergerak per frame.

## 7. Lampu menyala & lens flare

- Emissive interior lampu: naikkan `emissiveIntensity` (mis. tail 1.5 → 3.5) + `PointLight` kecil berwarna.
- **Flare** = sprite additive dari 2 layer `CanvasTexture`: (a) inti radial putih-hangat, (b) garis anamorphic horizontal (gradient panjang tipis). Update tiap frame:

```ts
const pulse = 0.5 + 0.5 * Math.sin(f * 0.28);
coreMat.opacity = 0.55 + 0.16 * pulse;
streakMat.opacity = 0.35 + 0.1 * pulse;
sprite.scale.set(1.2, 1.2, 1); // core; streak scale (5–9, 0.05–0.09)
```

- Kalikan intensitas dengan facing kamera (`smoothstep` dari `camera.position.z`) supaya flare muncul saat lampu menghadap lensa, dan tetap di posisi lampu (`sprite.position.copy(lightWorldPos)`).
- Jangan berlebihan: total opacity flare < 0.8; flash impact saja yang boleh > 1.

## 8. Post-processing (opsional)

Tanpa compositor pun sudah sinematik berkat ACES + env + flare sprite. Jika ingin ekstra:

```ts
import {EffectComposer} from 'three/addons/postprocessing/EffectComposer.js';
import {RenderPass} from 'three/addons/postprocessing/RenderPass.js';
import {UnrealBloomPass} from 'three/addons/postprocessing/UnrealBloomPass.js';
import {OutputPass} from 'three/addons/postprocessing/OutputPass.js';

const composer = new EffectComposer(renderer);
composer.addPass(new RenderPass(scene, camera));
const bloom = new UnrealBloomPass(new THREE.Vector2(OUT_W, OUT_H), 0.28, 0.5, 0.86); // strength, radius, threshold
composer.addPass(bloom);
composer.addPass(new OutputPass());
// render: composer.render() menggantikan renderer.render(scene, camera)
```

- Bloom: threshold 0.82–0.9 (hanya highlight/lampu), strength 0.2–0.4. Jangan sampai cat ikut berpendar.
- Depth of field bisa pakai `BokehPass` (focus = jarak target, aperture 0.00005–0.0002) atau `renderer` DOF jika tersedia; uji biaya bake di perangkat.
- Motion blur: tidak wajib. Untuk shake/velocity, tambahkan camera shake deterministik + speed streaks + flash di Remotion; atau render 2–3 subframe dengan jitter waktu lalu rerata (mahal).

## 9. Kamera & gerak sinematik

- Gunakan orbit polar: `pos = [r·sin(az), y, r·cos(az)]` dengan `az` derajat, `r` 5–9 (untuk objek 4.6 m), `y` 0.5–1.4, `fov` 28–36; `lookAt(target)` lalu `rotateZ(roll)` ±0.02 rad.
- Gerak lambat: `easeInOutCubic(t)` untuk orbit/reveal; `easeOutExpo` untuk snap masuk.
- Detail: kamera dekat (r 2.5–4) pada bagian objek, FOV 24–28, roll kecil.
- Velocity: orbit cepat 28°→146° + shake ±0.02 unit + roll osilasi.
- Emotion: orbit pelan dan berhenti di 3/4 belakang-depan.
- End card: nyaris statis (`lerp` kecil), subjek digeser ke sisi kanan via `target.x` agar ruang judul di kiri.
- Selalu tentukan frame per babak lebih dulu (beat map), lalu tulis `computePose(f)` dan `computeLightState(f)`.

## 10. Performa bake di perangkat

- PMREM sekali di init; hindari membuat tekstur/geometry baru di dalam loop `renderFrame`.
- Semua tekstur canvas dibuat sekali di luar loop; update uniform/opacity saja.
- Target waktu: 0.2 s/frame di preview 0.5×; 0.4–0.7 s/frame di 1080p.
- Uji dulu 11–30 frame pada momen kunci (satu frame per babak + frame cut) di `scale=0.5`, lihat contact sheet, baru bake penuh 720 frame.
- Jangan menjalankan bake berat bersamaan dengan render Remotion di perangkat yang sama.

## 11. Determinisme

```ts
export const rand = (seed: number) => {
  const x = Math.sin(seed * 127.1 + 311.7) * 43758.5453123;
  return x - Math.floor(x);
};
```

Semua posisi debu, streak, spark, getaran kamera, dan grain memakai `rand(seed konstan)` + `f` — bukan `Math.random()`, `Date.now()`, atau timer dinding — agar bake dan render bisa diulang identik.
