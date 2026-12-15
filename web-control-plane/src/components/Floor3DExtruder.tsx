import {useEffect, useRef, useState} from 'react';
import * as THREE from 'three';
import {OrbitControls} from 'three/examples/jsm/controls/OrbitControls.js';
import {RoomEnvironment} from 'three/examples/jsm/environments/RoomEnvironment.js';
import type {Anchor, Device, Floor, NavEdge, NavNode, WallPolygon} from '../types/ips';

interface Floor3DExtruderProps {
  floors: Floor[];
  walls: WallPolygon[];
  nodes: NavNode[];
  edges: NavEdge[];
  anchors: Anchor[];
  devices?: Device[];
  activeFloorCode: string;
  showAllFloors?: boolean;
  onSelectFloorCode?: (code: string) => void;
}

const FLOOR_W = 76;
const FLOOR_H = 44;

export function Floor3DExtruder({
  floors,
  walls,
  nodes,
  edges,
  anchors,
  devices = [],
  activeFloorCode,
  showAllFloors = true,
  onSelectFloorCode,
}: Floor3DExtruderProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const [exploded, setExploded] = useState(true);
  const explodedRef = useRef(exploded);
  explodedRef.current = exploded;

  const activeFloorRef = useRef(activeFloorCode);
  activeFloorRef.current = activeFloorCode;

  const devicesRef = useRef(devices);
  devicesRef.current = devices;

  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;

    const width = Math.max(container.clientWidth, 320);
    const height = Math.max(container.clientHeight, 320);

    let isSoftwareGl = false;
    try {
      const probeCanvas = document.createElement('canvas');
      const gl = probeCanvas.getContext('webgl2') || probeCanvas.getContext('webgl');
      const dbg = gl?.getExtension('WEBGL_debug_renderer_info');
      const rendererStr = dbg && gl ? String(gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL)) : '';
      isSoftwareGl = /swiftshader|llvmpipe|software|mesa/i.test(rendererStr);
    } catch {
      isSoftwareGl = true;
    }

    const renderer = new THREE.WebGLRenderer({antialias: !isSoftwareGl, powerPreference: 'high-performance'});
    renderer.setPixelRatio(isSoftwareGl ? 1 : Math.min(window.devicePixelRatio || 1, 2));
    renderer.setSize(width, height);
    renderer.toneMapping = THREE.ACESFilmicToneMapping;
    renderer.toneMappingExposure = 1.05;
    container.appendChild(renderer.domElement);

    const scene = new THREE.Scene();
    scene.background = new THREE.Color('#F3F4F6');

    const pmrem = new THREE.PMREMGenerator(renderer);
    const envTex = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
    scene.environment = envTex;

    const camera = new THREE.PerspectiveCamera(45, width / height, 0.2, 500);
    camera.position.set(44, 38, 52);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.enableDamping = true;
    controls.dampingFactor = 0.06;
    controls.maxPolarAngle = Math.PI * 0.48;
    controls.minDistance = 18;
    controls.maxDistance = 120;
    controls.target.set(0, 6, 0);

    scene.add(new THREE.HemisphereLight(0xffffff, 0xd8dce3, 0.85));
    const dir = new THREE.DirectionalLight(0xffffff, 0.9);
    dir.position.set(30, 55, 35);
    scene.add(dir);

    const grid = new THREE.GridHelper(110, 22, 0xd0d4dc, 0xe4e7ec);
    grid.position.y = -0.3;
    scene.add(grid);

    const geometries: THREE.BufferGeometry[] = [];
    const materials: THREE.Material[] = [];
    const floorGroups = new Map<string, THREE.Group>();
    const to3D = (xM: number, yM: number): [number, number] => [xM - FLOOR_W / 2, yM - FLOOR_H / 2];

    const nodeById = new Map(nodes.map((n) => [n.id, n]));
    const floorIdxMap = new Map(floors.map((f, idx) => [f.id, idx]));

    floors.forEach((fl, idx) => {
      const grp = new THREE.Group();
      grp.position.y = idx * 4.5;

      const slabGeo = new THREE.BoxGeometry(FLOOR_W * 0.9, 0.24, FLOOR_H * 0.9);
      const isFocused = fl.levelCode === activeFloorCode;
      const slabMat = new THREE.MeshStandardMaterial({
        color: isFocused ? 0xffffff : 0xf4f5f8,
        roughness: 0.72,
        metalness: 0.04,
        transparent: true,
        opacity: isFocused ? 0.92 : 0.68,
      });
      geometries.push(slabGeo);
      materials.push(slabMat);
      const slabMesh = new THREE.Mesh(slabGeo, slabMat);
      slabMesh.position.y = -0.14;
      grp.add(slabMesh);

      const edgesGeo = new THREE.EdgesGeometry(slabGeo);
      const lineMat = new THREE.LineBasicMaterial({color: isFocused ? 0x6b2d9e : 0xbac0ca});
      geometries.push(edgesGeo);
      materials.push(lineMat);
      grp.add(new THREE.LineSegments(edgesGeo, lineMat));

      const wallMat = new THREE.MeshStandardMaterial({
        color: 0xe36270,
        roughness: 0.45,
        metalness: 0.08,
        transparent: true,
        opacity: isFocused ? 0.56 : 0.28,
      });
      materials.push(wallMat);

      walls
        .filter((w) => w.floorId === fl.id && w.points.length >= 3)
        .forEach((wall) => {
          const shape = new THREE.Shape();
          wall.points.forEach((pt, pIdx) => {
            const [sx, sz] = to3D(pt.x, pt.y);
            if (pIdx === 0) shape.moveTo(sx, -sz);
            else shape.lineTo(sx, -sz);
          });
          shape.closePath();
          const extrudeGeo = new THREE.ExtrudeGeometry(shape, {depth: 2.35, bevelEnabled: false});
          extrudeGeo.rotateX(-Math.PI / 2);
          geometries.push(extrudeGeo);
          grp.add(new THREE.Mesh(extrudeGeo, wallMat));
        });

      const nodeGeo = new THREE.SphereGeometry(0.42, 12, 12);
      const nodeMat = new THREE.MeshStandardMaterial({color: 0x6b2d9e, emissive: 0x451270, emissiveIntensity: 0.35});
      geometries.push(nodeGeo);
      materials.push(nodeMat);

      nodes.filter((n) => n.floorId === fl.id).forEach((n) => {
        const [nx, nz] = to3D(n.xM, n.yM);
        const nm = new THREE.Mesh(nodeGeo, nodeMat);
        nm.position.set(nx, 0.35, nz);
        grp.add(nm);
      });

      const edgeMat = new THREE.MeshStandardMaterial({color: 0x7719aa, emissive: 0x5c1485, emissiveIntensity: 0.4});
      materials.push(edgeMat);

      edges.forEach((e) => {
        const a = nodeById.get(e.fromNodeId);
        const b = nodeById.get(e.toNodeId);
        if (!a || !b || a.floorId !== fl.id || b.floorId !== fl.id) return;
        const [ax, az] = to3D(a.xM, a.yM);
        const [bx, bz] = to3D(b.xM, b.yM);
        const curve = new THREE.LineCurve3(new THREE.Vector3(ax, 0.32, az), new THREE.Vector3(bx, 0.32, bz));
        const tubeGeo = new THREE.TubeGeometry(curve, 1, 0.14, 6, false);
        geometries.push(tubeGeo);
        grp.add(new THREE.Mesh(tubeGeo, edgeMat));
      });

      const qrMat = new THREE.MeshStandardMaterial({color: 0xd9a404, roughness: 0.3});
      const wifiMat = new THREE.MeshStandardMaterial({color: 0x1a7f3c, roughness: 0.3});
      const anchGeo = new THREE.CylinderGeometry(0.28, 0.28, 0.7, 10);
      geometries.push(anchGeo);
      materials.push(qrMat, wifiMat);

      anchors.filter((a) => a.floorId === fl.id).forEach((a) => {
        const [ax, az] = to3D(a.xM, a.yM);
        const am = new THREE.Mesh(anchGeo, a.anchorType === 'qr' ? qrMat : wifiMat);
        am.position.set(ax, 0.65, az);
        grp.add(am);
      });

      scene.add(grp);
      floorGroups.set(fl.levelCode, grp);
    });

    const verticalGroup = new THREE.Group();
    const vertShaftMat = new THREE.MeshStandardMaterial({
      color: 0x8b48c7,
      emissive: 0x4b167a,
      emissiveIntensity: 0.45,
      transparent: true,
      opacity: 0.78,
    });
    materials.push(vertShaftMat);
    scene.add(verticalGroup);

    const rebuildVerticalShafts = (spreadFactor: number) => {
      while (verticalGroup.children.length > 0) {
        const c = verticalGroup.children.pop();
        if (c instanceof THREE.Mesh) c.geometry.dispose();
      }
      edges.forEach((e) => {
        const a = nodeById.get(e.fromNodeId);
        const b = nodeById.get(e.toNodeId);
        if (!a || !b || a.floorId === b.floorId) return;
        const idxA = floorIdxMap.get(a.floorId) ?? 0;
        const idxB = floorIdxMap.get(b.floorId) ?? 0;
        const [ax, az] = to3D(a.xM, a.yM);
        const [bx, bz] = to3D(b.xM, b.yM);
        const curve = new THREE.LineCurve3(
          new THREE.Vector3(ax, idxA * 4.5 * spreadFactor + 0.3, az),
          new THREE.Vector3(bx, idxB * 4.5 * spreadFactor + 0.3, bz),
        );
        verticalGroup.add(new THREE.Mesh(new THREE.TubeGeometry(curve, 1, 0.22, 8, false), vertShaftMat));
      });
    };
    rebuildVerticalShafts(exploded ? 1.8 : 1.0);

    const fleetGroup = new THREE.Group();
    const devConeGeo = new THREE.ConeGeometry(0.75, 1.9, 12);
    devConeGeo.rotateX(Math.PI / 2);
    const devMat = new THREE.MeshStandardMaterial({color: 0x7719aa, emissive: 0x5c1485, emissiveIntensity: 0.6});
    geometries.push(devConeGeo);
    materials.push(devMat);
    scene.add(fleetGroup);

    const deviceMeshes = new Map<string, THREE.Mesh>();
    let spreadCurrent = exploded ? 1.8 : 1.0;
    let rafId = 0;
    let disposed = false;
    const clock = new THREE.Clock();

    const animate = () => {
      if (disposed) return;
      const dt = Math.min(clock.getDelta(), 0.1);
      const targetSpread = explodedRef.current ? 1.85 : 1.0;
      const prevSpread = spreadCurrent;
      spreadCurrent = THREE.MathUtils.damp(spreadCurrent, targetSpread, 6, dt);

      floors.forEach((fl, idx) => {
        const grp = floorGroups.get(fl.levelCode);
        if (!grp) return;
        grp.visible = showAllFloors || fl.levelCode === activeFloorRef.current;
        grp.position.y = idx * 4.5 * spreadCurrent;
      });
      if (Math.abs(spreadCurrent - prevSpread) > 0.01) rebuildVerticalShafts(spreadCurrent);

      const activeDevs = devicesRef.current.filter((d) => d.status === 'transmitting');
      const seenCodes = new Set<string>();
      activeDevs.forEach((d) => {
        seenCodes.add(d.deviceCode);
        let mesh = deviceMeshes.get(d.deviceCode);
        if (!mesh) {
          mesh = new THREE.Mesh(devConeGeo, devMat);
          fleetGroup.add(mesh);
          deviceMeshes.set(d.deviceCode, mesh);
        }
        const fIdx = floors.findIndex((f) => f.levelCode === d.floorCode);
        const fy = (fIdx >= 0 ? fIdx : 0) * 4.5 * spreadCurrent + 1.1;
        const [dx, dz] = to3D(d.xM, d.yM);
        mesh.position.set(dx, fy, dz);
        mesh.rotation.y = (-d.headingDeg * Math.PI) / 180;
        mesh.visible = showAllFloors || d.floorCode === activeFloorRef.current;
      });
      deviceMeshes.forEach((mesh, code) => {
        if (!seenCodes.has(code)) {
          fleetGroup.remove(mesh);
          deviceMeshes.delete(code);
        }
      });

      controls.update();
      renderer.render(scene, camera);

      if (isSoftwareGl) {
        setTimeout(() => {
          if (!disposed) rafId = requestAnimationFrame(animate);
        }, 32);
      } else {
        rafId = requestAnimationFrame(animate);
      }
    };
    rafId = requestAnimationFrame(animate);

    const ro = new ResizeObserver(() => {
      if (!container || disposed) return;
      const w = Math.max(container.clientWidth, 320);
      const h = Math.max(container.clientHeight, 320);
      camera.aspect = w / h;
      camera.updateProjectionMatrix();
      renderer.setSize(w, h);
    });
    ro.observe(container);

    return () => {
      disposed = true;
      cancelAnimationFrame(rafId);
      ro.disconnect();
      controls.dispose();
      geometries.forEach((g) => g.dispose());
      materials.forEach((m) => m.dispose());
      while (verticalGroup.children.length > 0) {
        const c = verticalGroup.children.pop();
        if (c instanceof THREE.Mesh) c.geometry.dispose();
      }
      envTex.dispose();
      pmrem.dispose();
      renderer.dispose();
      if (renderer.domElement.parentNode === container) container.removeChild(renderer.domElement);
    };
  }, [floors, walls, nodes, edges, anchors, activeFloorCode, showAllFloors]);

  return (
    <div className="relative w-full h-full rounded-xl border border-[#E0E0E0] overflow-hidden bg-[#F3F4F6]">
      <div ref={containerRef} className="w-full h-full" />
      <div className="absolute top-3 left-3 z-10 flex items-center gap-2">
        <div className="px-3 py-1.5 rounded-md bg-white/95 border border-[#E0E0E0] text-xs font-semibold text-[#2E3036] shadow-xs">
          3D Multi-Floor Extrusion • {floors.map((f) => f.levelCode).join(' / ') || 'Levels'}
        </div>
        <button
          type="button"
          onClick={() => setExploded((v) => !v)}
          className="px-2.5 py-1.5 rounded-md bg-[#E8DDF7] border border-[#D3BEEB] text-xs font-semibold text-[#6B2D9E] hover:bg-[#D9C8F0] transition-colors cursor-pointer"
        >
          {exploded ? 'Collapse Stack' : 'Explode Floors'}
        </button>
      </div>
      {onSelectFloorCode && (
        <div className="absolute bottom-3 left-3 z-10 flex items-center gap-1 bg-white/95 border border-[#E0E0E0] rounded-lg p-1 shadow-xs">
          {floors.map((f) => {
            const active = f.levelCode === activeFloorCode;
            return (
              <button
                key={f.id}
                type="button"
                onClick={() => onSelectFloorCode(f.levelCode)}
                className="px-2.5 py-1 rounded text-xs font-semibold cursor-pointer transition-colors"
                style={{backgroundColor: active ? '#6B2D9E' : 'transparent', color: active ? '#FFFFFF' : '#4A4D55'}}
              >
                {f.levelCode} ({f.elevationM.toFixed(1)}m)
              </button>
            );
          })}
        </div>
      )}
      <div className="absolute bottom-3 right-3 z-10 px-2.5 py-1 rounded bg-white/90 border border-[#E0E0E0] text-[11px] text-[#5C5E66]">
        Drag to orbit • Scroll to zoom • Vertical shafts bridge {floors.map((f) => f.levelCode).join(' ↔ ') || 'floors'}
      </div>
    </div>
  );
}
