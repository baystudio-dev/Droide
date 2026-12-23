// Placeholder scene for the template bake page.
// Replace this file with your real Three.js studio/hero/director
// (recipes: references/threejs-realism.md and references/modeling-3d.md).
//
// Contract used by bake/index.ts:
//   TOTAL_FRAMES                 total film frames (720 for 24 s @ 30 fps)
//   createDirector(renderer, scene, camera) → {renderFrame(frame), debugInfo?}
//   renderFrame(frame) MUST draw exactly one deterministic frame into `renderer`.
import * as THREE from 'three';

export const TOTAL_FRAMES = 720;

export type Director = {
  renderFrame: (frame: number) => void;
  debugInfo?: () => unknown;
};

export async function createDirector(
  renderer: THREE.WebGLRenderer,
  scene: THREE.Scene,
  camera: THREE.PerspectiveCamera,
): Promise<Director> {
  scene.background = new THREE.Color(0x050506);
  scene.fog = new THREE.FogExp2(0x070605, 0.02);

  // Minimal PBR proof object so the bake page visibly works before you add the hero.
  const hero = new THREE.Mesh(
    new THREE.TorusKnotGeometry(1.15, 0.34, 220, 32),
    new THREE.MeshPhysicalMaterial({
      color: 0xc40f08,
      metalness: 0.55,
      roughness: 0.26,
      clearcoat: 1,
      clearcoatRoughness: 0.05,
      envMapIntensity: 1.2,
    }),
  );
  hero.castShadow = true;
  scene.add(hero);

  const floor = new THREE.Mesh(
    new THREE.CircleGeometry(14, 64),
    new THREE.MeshStandardMaterial({color: 0x08090c, metalness: 0.85, roughness: 0.22}),
  );
  floor.rotation.x = -Math.PI / 2;
  floor.position.y = -1.7;
  floor.receiveShadow = true;
  scene.add(floor);

  const key = new THREE.DirectionalLight(0xfff0dd, 2.6);
  key.position.set(4.2, 6.4, 3.8);
  key.castShadow = true;
  key.shadow.mapSize.set(1024, 1024);
  scene.add(key);
  const rim = new THREE.DirectionalLight(0xffd2a8, 2.2);
  rim.position.set(-5, 4.2, -4);
  scene.add(rim);
  scene.add(new THREE.HemisphereLight(0xbfd0ff, 0x1a0705, 0.35));

  return {
    renderFrame(frame: number) {
      const t = frame / TOTAL_FRAMES;
      const az = t * Math.PI * 2;
      hero.rotation.y = az * 0.6;
      hero.position.y = Math.sin(az * 2) * 0.12;
      camera.position.set(Math.sin(az) * 5.4, 1.5, Math.cos(az) * 5.4);
      camera.lookAt(0, 0, 0);
      renderer.render(scene, camera);
    },
    debugInfo: () => ({placeholder: true, frames: TOTAL_FRAMES}),
  };
}
