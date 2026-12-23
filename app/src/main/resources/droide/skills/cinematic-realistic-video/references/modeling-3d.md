# Membuat & menyiapkan file 3D realistis (GLB) untuk film

Realisme sebuah objek 3D = **20% geometri, 40% material/tekstur, 40% cahaya**. Jangan kejar jutaan poligon; kejar siluet bersih, bevel, UV, PBR lengkap, dan pencahayaan yang benar.

## 1. Pilih jalur produksi aset

| Jalur | Cocok untuk | Waktu | Catatan |
| --- | --- | --- | --- |
| **A. GLB siap pakai** | mobil, motor, sepatu, kamera, jam, produk nyata | cepat | unduh dari sumber berlisensi, cek skala/orientasi, optimasi |
| **B. Prosedural Three.js** | botol, kaleng, parfum, speaker, jam, ponsel, produk geometris | sedang | tanpa file GLB; `LatheGeometry`, `ExtrudeGeometry`, `RoundedBoxGeometry`, `TorusGeometry` + PBR |
| **C. Blender headless** | edit/optimasi GLB/OBJ/FBX, decimate, re-pivot, bake | sedang–lambat | `blender -b -P script.py -- in out`; hanya jika Blender tersedia |
| **D. Footage nyata** | produk yang sudah difoto/difilm | cepat | lihat `editing-footage.md` |

> Di perangkat Android ini jangan berharap Blender/tool GUI berat terpasang. Cek dulu (`command -v blender`); jika tidak ada, pakai jalur A atau B. Jangan habiskan waktu memasang toolchain besar tanpa izin user.

### A. Mendapatkan GLB siap pakai

1. Sumber berlisensi jelas: Poly Haven (CC0), Sketchfab (filter CC), Quaternius/Kenney (CC0, kualitas stylized), aset resmi merek (press kit), atau file dari user.
2. Simpan ke `public/models/<nama>.glb` (+ folder `textures/` bila eksternal). Jangan hapus/ubah file asli user.
3. Catat lisensi/kredit di `README.md`.
4. **Selalu inspeksi** sebelum dipakai (bagian 4). Jangan asal load.

### B. Membuat objek prosedural yang tetap realistis (tanpa GLB)

Kunci: proporsi presisi, bevel di semua sudut tajam, material fisik, detail kecil (mur, celah, label), dan environment map.

```ts
import * as THREE from 'three';
import {RoundedBoxGeometry} from 'three/addons/geometries/RoundedBoxGeometry.js';

// 1 unit = 1 meter. Contoh: botol parfum kaca 0.09 x 0.16 x 0.045 m
function latheProfile(points: [number, number][], segments = 96) {
  const geo = new THREE.LatheGeometry(points.map(([x, y]) => new THREE.Vector2(x, y)), segments);
  geo.computeVertexNormals();
  return geo;
}

const glassMat = new THREE.MeshPhysicalMaterial({
  color: 0xffffff, metalness: 0, roughness: 0.04,
  transmission: 1, thickness: 0.02, ior: 1.52,
  clearcoat: 1, clearcoatRoughness: 0.03, envMapIntensity: 1.4,
});
const liquidMat = new THREE.MeshPhysicalMaterial({
  color: 0xc9771a, roughness: 0.08, transmission: 0.65, thickness: 0.04, ior: 1.36, attenuationColor: new THREE.Color(0x7a2b05), attenuationDistance: 0.08,
});
const metalMat = new THREE.MeshPhysicalMaterial({color: 0xd8b98a, metalness: 1, roughness: 0.18, envMapIntensity: 1.3});
```

Resep bentuk umum:

- **Botol/kosmetik**: `LatheGeometry` (profil 12–20 titik, radius 0.03–0.05), cairan = lathe lebih kecil + `transmission`, tutup = cylinder/`LatheGeometry` dengan knurling (banyak segmen kecil atau normal map), label = `CanvasTexture` di plane melengkung (`CylinderGeometry` open-ended) atau decal.
- **Ponsel/gadget**: `RoundedBoxGeometry(w, h, d, 8, radius)` untuk bodi, layar = plane dengan `MeshBasicMaterial` + `CanvasTexture` UI (emissive, `toneMapped:false`), kamera = cylinder kecil gelap + ring metal, tombol = box tipis.
- **Speaker**: cylinder body + ring LED emissive + grill fabric (`MeshStandardMaterial` roughness 0.95 + bump/normal CanvasTexture).
- **Jam tangan**: case cylinder + bezel torus + `ExtrudeGeometry` jam/strap; kaca `transmission`; brushing = roughness map anisotropik atau noise halus di roughnessMap.
- **Kaleng/minuman**: cylinder + top/bottom rim torus + `CanvasTexture` label 2048×1024 + kondensasi (normal map tetesan) untuk kesan dingin.
- **Parfum/objek abstrak**: lathe + `transmission` + interior liquid + backlight spot.

Selalu: `castShadow = true`, `receiveShadow = true`, bevel radius 0.5–2 mm, dan tambahkan `contact shadow` di lantai.

### C. Blender headless (jika tersedia)

```bash
blender -b -P scripts/prep-model.py -- public/models/raw.glb public/models/hero.glb
```

```python
# scripts/prep-model.py
import bpy, sys
args = sys.argv[sys.argv.index("--") + 1:]
src, dst = args[0], args[1]
bpy.ops.wm.read_factory_settings(use_empty=True)
ext = src.lower().rsplit(".", 1)[-1]
if ext in ("glb", "gltf"): bpy.ops.import_scene.gltf(filepath=src)
elif ext == "fbx": bpy.ops.import_scene.fbx(filepath=src)
elif ext == "obj": bpy.ops.wm.obj_import(filepath=src)
elif ext == "stl": bpy.ops.wm.stl_import(filepath=src)

meshes = [o for o in bpy.context.scene.objects if o.type == "MESH"]
for o in meshes:
    bpy.context.view_layer.objects.active = o
    o.select_set(True)
    bpy.ops.object.transform_apply(location=False, rotation=True, scale=True)  # skala non-uniform dibuang
    bpy.ops.object.shade_smooth()
    o.select_set(False)

# opsional: decimate jika terlalu berat
for o in meshes:
    tris = sum(len(p.vertices) - 2 for p in o.data.polygons)
    if tris > 400_000:
        m = o.modifiers.new("dec", "DECIMATE"); m.ratio = 0.45
        bpy.context.view_layer.objects.active = o
        bpy.ops.object.modifier_apply(modifier=m.name)

bpy.ops.export_scene.gltf(
    filepath=dst, export_format="GLB", export_apply=True, export_yup=True,
    export_texcoords=True, export_normals=True, export_tangents=True,
    export_materials="EXPORT", export_image_format="AUTO",
    export_draco_mesh_compression_enable=True,
    export_draco_mesh_compression_level=6,
    export_cameras=False, export_lights=False,
)
```

Tips Blender:
- Satuan meter, +Y up, objek menghadap **-Z** di glTF (front = -Z).
- Origin di tengah-tengah lantai (telapak menyentuh Y=0).
- Parts yang beranimasi (roda, pintu, tutup) harus node terpisah dengan origin di pivot.
- UV: `bpy.ops.uv.smart_project(angle_limit=66, island_margin=0.02)` untuk objek baru; pertahankan UV asli jika sudah ada.
- Blender 4.1+: tidak ada lagi `use_auto_smooth`; gunakan `bpy.ops.object.shade_auto_smooth(angle=0.61)` atau modifier Smooth by Angle.

## 2. Anatomi GLB yang sehat

- **Skala**: 1 unit = 1 m; bounding box realistis (mobil ±4.6×2.0×1.35 m, botol ±0.09 m). Jangan campur unit cm/mm.
- **Orientasi**: +Y up, depan menghadap -Z; roda di ±X dan ±Z.
- **Hierarki**: root → body, wheel_fl, wheel_fr, wheel_rl, wheel_rr, lights, glass, interior, dst.
- **Poly budget**: hero 80k–350k segitiga; bagian kecil <20k. Draco compression level 6.
- **Tekstur**: 1K–2K (maks 4K untuk hero); format JPEG/PNG/WebP di dalam GLB; baseColor sRGB, normal/roughness/metalness linear (jangan diberi sRGB).
- **PBR**: gunakan `KHR_materials_clearcoat`, `KHR_materials_transmission`, `KHR_materials_ior`; hindari material Phong/specular lama.
- **Material bernama jelas**: `paint`, `glass`, `tire`, `chrome`, `headlight`, `taillight`, `led`, `interior`, `carbon`.
- **Hindari**: objek duplikat bertumpuk, n-gon (triangulasi saat ekspor), texture 8K, puluhan material kecil, node kosong berlebihan.

## 3. Loader Three.js
```ts
import {GLTFLoader} from 'three/addons/loaders/GLTFLoader.js';
import {DRACOLoader} from 'three/addons/loaders/DRACOLoader.js';

const draco = new DRACOLoader().setDecoderPath('/draco/');
const gltf = await new GLTFLoader().setDRACOLoader(draco).loadAsync('/models/hero.glb');
const root = gltf.scene;
const box = new THREE.Box3().setFromObject(root);
const size = box.getSize(new THREE.Vector3());
const center = box.getCenter(new THREE.Vector3());
root.position.sub(center);                 // pusatkan dulu, lalu fit ke ukuran target
const fit = 4.6 / Math.max(size.x, size.z); // panjang 4.6 m
root.scale.setScalar(fit);
const box2 = new THREE.Box3().setFromObject(root);
root.position.y -= box2.min.y;              // telapak di lantai
root.traverse((o) => {
  const m = o as THREE.Mesh;
  if (m.isMesh) {
    m.castShadow = true; m.receiveShadow = true;
    const mats = Array.isArray(m.material) ? m.material : [m.material];
    for (const mat of mats) {
      const std = mat as THREE.MeshStandardMaterial;
      std.envMapIntensity = 1.2;
      if (/paint/i.test(std.name)) { /* ganti MeshPhysicalMaterial cat */ }
    }
  }
});
```

> Catatan: `GLTFLoader` memakai `import.meta.url`; saat bundle esbuild pakai `--define:import.meta.url='"http://127.0.0.1:8130/bake.js"'`. Salin wasm Draco ke `public/draco/`.

## 4. Inspeksi wajib sebelum dipakai (bake probe)

Tulis `bake/probe.ts` kecil yang merender 6 frame: depan (-Z), belakang (+Z), kiri, kanan, 3/4 depan, 3/4 belakang; log:

```ts
const box = new THREE.Box3().setFromObject(root);
console.log('bounds', box.min.toArray(), box.max.toArray());
const names: string[] = []; const mats = new Map<string, number>();
root.traverse((o) => {
  const m = o as THREE.Mesh;
  if (!m.isMesh) return;
  names.push(m.name);
  const arr = Array.isArray(m.material) ? m.material : [m.material];
  for (const x of arr) mats.set(x.name || '(noname)', (mats.get(x.name || '(noname)') ?? 0) + 1);
});
console.log('meshes', names.join(', '));
console.log('materials', [...mats.entries()]);
```

Buka via `droide_browser` (WebGL hanya di sana), lihat contact sheet 6 arah, catat: nama node roda/lampu, arah hadap, skala, material. Semua koordinat di `director.ts` mengacu pada hasil probe ini.

## 5. Override material untuk tampilan film

```ts
const paint = new THREE.MeshPhysicalMaterial({
  color: new THREE.Color(0xc40f08), metalness: 0.55, roughness: 0.27,
  clearcoat: 1, clearcoatRoughness: 0.045, envMapIntensity: 1.15,
});
```

| Bagian | Resep material |
| --- | --- |
| Cat body | `MeshPhysicalMaterial`, color aksen, metalness 0.4–0.6, roughness 0.22–0.32, clearcoat 1, clearcoatRoughness 0.03–0.08 |
| Kaca | `transmission 1`, roughness 0.02–0.06, ior 1.5, thickness 0.01–0.02, transparent, clearcoat 1 |
| Chrome | metalness 1, roughness 0.05–0.12, color 0xffffff |
| Karet/tire | color 0x0b0b0c, roughness 0.85–0.95, metalness 0 |
| Carbon | map/normal karbon, roughness 0.3, clearcoat 1 (atau warna 0x0a0a0a + normal) |
| Interior | roughness 0.6–0.8, kulit = bump halus |
| Lampu (emissive) | `MeshStandardMaterial` dengan `emissive` aksen, `emissiveIntensity` 2–6; dipakai untuk flare & pool |
| Disc brake | metalness 1, roughness 0.35–0.45, color 0x8a8a8a |

Untuk roda: `mesh.rotation.x -= spin` (atau sumbu lokal yang benar sesuai probe). Jika pivot roda tidak di tengah, bungkus dalam `Group` di posisi hub lalu offset mesh `-hubCenter`, atau betulkan di Blender.

## 6. Jika model tidak realistis

- Siluet kotak-kotak → tambah bevel/subdivision atau ganti model.
- Tampak plastik → naikkan clearcoat/metalness bertahap, turunkan roughness, tambah peta normal halus, pasang PMREM environment.
- Mengambang → perbaiki origin/telapak ke Y=0 + contact shadow.
- Terlalu bersih → tambah micro-scratch roughness map, debu halus, asimetri kecil.
