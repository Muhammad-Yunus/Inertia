import {useEffect, useRef, useState} from 'react';
import * as THREE from 'three';
import {OrbitControls} from 'three/examples/jsm/controls/OrbitControls.js';
import {RoomEnvironment} from 'three/examples/jsm/environments/RoomEnvironment.js';
import type {Anchor, Device, Floor, NavEdge, NavNode, WallPolygon} from '../types/ips';
import {getFloorCadCornersWorld, getWorldBounds} from '../utils/helmert';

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

function buildCadQuadGeometry(
  cornersWorld: [ {x: number; y: number}, {x: number; y: number}, {x: number; y: number}, {x: number; y: number} ],
  centerX: number,
  centerY: number,
): THREE.BufferGeometry {
  // Corners: 0=top-left (u=0,v=1), 1=top-right (u=1,v=1), 2=bottom-right (u=1,v=0), 3=bottom-left (u=0,v=0)
  const [tl, tr, br, bl] = cornersWorld.map((pt) => [pt.x - centerX, pt.y - centerY] as const);
  const positions = new Float32Array([
    tl[0], 0.025, tl[1],
    tr[0], 0.025, tr[1],
    br[0], 0.025, br[1],
    bl[0], 0.025, bl[1],
  ]);
  const normals = new Float32Array([
    0, 1, 0,
    0, 1, 0,
    0, 1, 0,
    0, 1, 0,
  ]);
  const uvs = new Float32Array([
    0, 1,
    1, 1,
    1, 0,
    0, 0,
  ]);
  const geo = new THREE.BufferGeometry();
  geo.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geo.setAttribute('normal', new THREE.BufferAttribute(normals, 3));
  geo.setAttribute('uv', new THREE.BufferAttribute(uvs, 2));
  geo.setIndex([0, 3, 2, 0, 2, 1]);
  return geo;
}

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
  const [showCadOverlay, setShowCadOverlay] = useState(true);
  const [hudOpen, setHudOpen] = useState(true);
  const resetCamSignalRef = useRef(0);
  const explodedRef = useRef(exploded);
  explodedRef.current = exploded;

  const activeFloorRef = useRef(activeFloorCode);
  activeFloorRef.current = activeFloorCode;

  const devicesRef = useRef(devices);
  devicesRef.current = devices;

  const showCadRef = useRef(showCadOverlay);
  showCadRef.current = showCadOverlay;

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
      gl?.getExtension('WEBGL_lose_context')?.loseContext();
      isSoftwareGl = /swiftshader|llvmpipe|softpipe|software|mesa|basic render/i.test(rendererStr);
    } catch {
      isSoftwareGl = true;
    }

    const renderer = new THREE.WebGLRenderer({antialias: !isSoftwareGl, powerPreference: 'high-performance'});
    renderer.outputColorSpace = THREE.SRGBColorSpace;
    renderer.setPixelRatio(isSoftwareGl ? 1 : Math.min(window.devicePixelRatio || 1, 2));
    renderer.setSize(width, height);
    renderer.toneMapping = THREE.ACESFilmicToneMapping;
    renderer.toneMappingExposure = 1.06;
    container.appendChild(renderer.domElement);

    const scene = new THREE.Scene();
    scene.background = new THREE.Color('#F3F4F6');
    scene.fog = new THREE.Fog('#F3F4F6', 140, 380);

    const pmrem = new THREE.PMREMGenerator(renderer);
    const envTex = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
    scene.environment = envTex;

    const bounds = getWorldBounds(floors, walls, nodes, anchors);
    const maxSpan = Math.max(bounds.spanX, bounds.spanY, 36);
    const maxElev = floors.reduce((m, f) => Math.max(m, f.elevationM), 0);

    const camera = new THREE.PerspectiveCamera(45, width / height, 0.2, 600);
    const defaultCamPos = new THREE.Vector3(maxSpan * 0.62, Math.max(24, maxSpan * 0.48), maxSpan * 0.74);
    const defaultTarget = new THREE.Vector3(0, maxElev * 0.7, 0);
    camera.position.copy(defaultCamPos);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.enableDamping = !isSoftwareGl;
    controls.dampingFactor = 0.07;
    controls.maxPolarAngle = Math.PI * 0.48;
    controls.minDistance = 12;
    controls.maxDistance = Math.max(180, maxSpan * 2.8);
    controls.target.copy(defaultTarget);

    // Warm key directional light + cool hemisphere fill
    scene.add(new THREE.HemisphereLight(0xf6f8ff, 0xd8d3e2, 0.85));
    const dir = new THREE.DirectionalLight(0xfff8f0, 0.95);
    dir.position.set(maxSpan * 0.5, maxSpan * 0.85, maxSpan * 0.45);
    scene.add(dir);

    const gridSize = Math.ceil(Math.max(bounds.spanX, bounds.spanY) * 1.45 / 10) * 10;
    const grid = new THREE.GridHelper(gridSize, Math.max(12, Math.round(gridSize / 5)), 0xd0d4dc, 0xe4e7ec);
    const minFloorY = floors.length > 0 ? Math.min(...floors.map((f) => f.elevationM * 1.65)) : 0;
    grid.position.y = Math.min(0, minFloorY) - 0.5;
    scene.add(grid);

    const geometries: THREE.BufferGeometry[] = [];
    const materials: THREE.Material[] = [];
    const textures: THREE.Texture[] = [];
    const floorGroups = new Map<string, THREE.Group>();
    const cadPlaneMeshes: THREE.Mesh[] = [];
    const to3D = (xM: number, yM: number): [number, number] => [xM - bounds.centerX, yM - bounds.centerY];

    const sortedFloors = [...floors].sort((a, b) => a.elevationM - b.elevationM);
    const nodeById = new Map(nodes.map((n) => [n.id, n]));
    const floorOrderMap = new Map(sortedFloors.map((f, idx) => [f.id, idx]));

    const computeFloorY = (fl: Floor, idx: number, spread: number) =>
      fl.elevationM * spread + idx * (spread - 1) * 1.35;

    const maxAniso = Math.min(8, renderer.capabilities.getMaxAnisotropy() || 1);

    sortedFloors.forEach((fl, idx) => {
      const grp = new THREE.Group();
      grp.position.y = computeFloorY(fl, idx, explodedRef.current ? 1.65 : 1.0);

      const corners = getFloorCadCornersWorld(fl);
      const xs = corners.map((c) => c.x);
      const ys = corners.map((c) => c.y);
      const flMinX = Math.min(...xs);
      const flMaxX = Math.max(...xs);
      const flMinY = Math.min(...ys);
      const flMaxY = Math.max(...ys);
      const slabW = Math.max(12, flMaxX - flMinX);
      const slabH = Math.max(12, flMaxY - flMinY);
      const slabCx = (flMinX + flMaxX) / 2 - bounds.centerX;
      const slabCz = (flMinY + flMaxY) / 2 - bounds.centerY;

      const slabGeo = new THREE.BoxGeometry(slabW, 0.24, slabH);
      const isFocused = fl.levelCode === activeFloorCode;
      const slabMat = new THREE.MeshStandardMaterial({
        color: isFocused ? 0xffffff : 0xf4f5f8,
        roughness: 0.82,
        metalness: 0.04,
        transparent: true,
        opacity: isFocused ? 0.94 : 0.72,
      });
      geometries.push(slabGeo);
      materials.push(slabMat);
      const slabMesh = new THREE.Mesh(slabGeo, slabMat);
      slabMesh.position.set(slabCx, -0.14, slabCz);
      grp.add(slabMesh);

      const edgesGeo = new THREE.EdgesGeometry(slabGeo);
      const lineMat = new THREE.LineBasicMaterial({color: isFocused ? 0x6b2d9e : 0xbac0ca});
      geometries.push(edgesGeo);
      materials.push(lineMat);
      const edgeLines = new THREE.LineSegments(edgesGeo, lineMat);
      edgeLines.position.copy(slabMesh.position);
      grp.add(edgeLines);

      // Map actual 2D CAD floor plan onto 3D slab using Helmert-projected corners
      if (fl.cadAssetUrl) {
        const cadGeo = buildCadQuadGeometry(corners, bounds.centerX, bounds.centerY);
        const cadMat = new THREE.MeshStandardMaterial({
          color: 0xffffff,
          roughness: 0.88,
          metalness: 0.02,
          transparent: true,
          opacity: isFocused ? 0.95 : 0.65,
          polygonOffset: true,
          polygonOffsetFactor: -1,
          polygonOffsetUnits: -1,
          side: THREE.DoubleSide,
        });
        geometries.push(cadGeo);
        materials.push(cadMat);
        const cadMesh = new THREE.Mesh(cadGeo, cadMat);
        cadMesh.visible = showCadRef.current;
        grp.add(cadMesh);
        cadPlaneMeshes.push(cadMesh);

        const img = new Image();
        img.crossOrigin = 'anonymous';
        img.onload = () => {
          if (disposed || img.naturalWidth <= 0 || img.naturalHeight <= 0) return;
          const texW = 1024;
          const aspect = img.naturalHeight / img.naturalWidth;
          const texH = Math.max(256, Math.min(1024, Math.round(texW * aspect)));
          const canvas = document.createElement('canvas');
          canvas.width = texW;
          canvas.height = texH;
          const ctx = canvas.getContext('2d');
          if (ctx) {
            ctx.fillStyle = '#FFFFFF';
            ctx.fillRect(0, 0, texW, texH);
            ctx.drawImage(img, 0, 0, texW, texH);
            const tex = new THREE.CanvasTexture(canvas);
            tex.colorSpace = THREE.SRGBColorSpace;
            tex.anisotropy = maxAniso;
            tex.needsUpdate = true;
            textures.push(tex);
            cadMat.map = tex;
            cadMat.needsUpdate = true;
          }
        };
        img.onerror = () => {
          // Keep neutral floor slab if CAD raster cannot be decoded
        };
        img.src = fl.cadAssetUrl;
      }

      const wallHeight = Math.max(1.8, Math.min(3.4, (fl.heightM || 3.6) * 0.68));
      const wallMat = new THREE.MeshStandardMaterial({
        color: isFocused ? 0xd94b5a : 0xe37c86,
        roughness: 0.42,
        metalness: 0.12,
        transparent: true,
        opacity: isFocused ? 0.68 : 0.34,
      });
      materials.push(wallMat);

      walls
        .filter((w) => w.floorId === fl.id && w.points.length >= 3)
        .forEach((wall) => {
          const cleanPts: Array<[number, number]> = [];
          for (const pt of wall.points) {
            if (!Number.isFinite(pt.x) || !Number.isFinite(pt.y)) continue;
            const [sx, sz] = to3D(pt.x, pt.y);
            const prev = cleanPts[cleanPts.length - 1];
            if (!prev || Math.hypot(sx - prev[0], -sz - prev[1]) >= 0.01) {
              cleanPts.push([sx, -sz]);
            }
          }
          if (cleanPts.length >= 2) {
            const first = cleanPts[0];
            const last = cleanPts[cleanPts.length - 1];
            if (Math.hypot(first[0] - last[0], first[1] - last[1]) < 0.01) {
              cleanPts.pop();
            }
          }
          if (cleanPts.length < 3) return;
          let area2 = 0;
          for (let i = 0; i < cleanPts.length; i++) {
            const [x1, y1] = cleanPts[i];
            const [x2, y2] = cleanPts[(i + 1) % cleanPts.length];
            area2 += x1 * y2 - x2 * y1;
          }
          if (Math.abs(area2) * 0.5 < 0.005) return;

          const shape = new THREE.Shape();
          cleanPts.forEach(([sx, sy], pIdx) => {
            if (pIdx === 0) shape.moveTo(sx, sy);
            else shape.lineTo(sx, sy);
          });
          shape.closePath();
          const extrudeGeo = new THREE.ExtrudeGeometry(shape, {
            depth: wallHeight,
            bevelEnabled: true,
            bevelThickness: 0.04,
            bevelSize: 0.04,
            bevelSegments: 1,
          });
          extrudeGeo.rotateX(-Math.PI / 2);
          geometries.push(extrudeGeo);
          grp.add(new THREE.Mesh(extrudeGeo, wallMat));
        });

      const nodeGeo = new THREE.SphereGeometry(0.44, 12, 12);
      const corridorMat = new THREE.MeshStandardMaterial({color: 0x6b2d9e, emissive: 0x451270, emissiveIntensity: 0.35});
      const connectorMat = new THREE.MeshStandardMaterial({color: 0x4a1878, emissive: 0x6b2d9e, emissiveIntensity: 0.55});
      const destMat = new THREE.MeshStandardMaterial({color: 0x1a7f3c, emissive: 0x0f5326, emissiveIntensity: 0.35});
      geometries.push(nodeGeo);
      materials.push(corridorMat, connectorMat, destMat);

      nodes
        .filter((n) => n.floorId === fl.id)
        .forEach((n) => {
          const [nx, nz] = to3D(n.xM, n.yM);
          const mat =
            n.nodeType === 'stairs' || n.nodeType === 'elevator'
              ? connectorMat
              : n.nodeType === 'room' || n.nodeType === 'entrance'
                ? destMat
                : corridorMat;
          const nm = new THREE.Mesh(nodeGeo, mat);
          nm.position.set(nx, 0.35, nz);
          grp.add(nm);
        });

      const edgeMat = new THREE.MeshStandardMaterial({color: 0x7719aa, emissive: 0x5c1485, emissiveIntensity: 0.38});
      materials.push(edgeMat);

      edges.forEach((e) => {
        const a = nodeById.get(e.fromNodeId);
        const b = nodeById.get(e.toNodeId);
        if (!a || !b || a.floorId !== fl.id || b.floorId !== fl.id) return;
        const [ax, az] = to3D(a.xM, a.yM);
        const [bx, bz] = to3D(b.xM, b.yM);
        if (Math.hypot(bx - ax, bz - az) < 0.05) return;
        const curve = new THREE.LineCurve3(new THREE.Vector3(ax, 0.32, az), new THREE.Vector3(bx, 0.32, bz));
        const tubeGeo = new THREE.TubeGeometry(curve, 1, 0.14, 6, false);
        geometries.push(tubeGeo);
        grp.add(new THREE.Mesh(tubeGeo, edgeMat));
      });

      const qrMat = new THREE.MeshStandardMaterial({color: 0xd9a404, roughness: 0.28, metalness: 0.2});
      const wifiMat = new THREE.MeshStandardMaterial({color: 0x1a7f3c, roughness: 0.3, metalness: 0.2});
      const anchGeo = new THREE.CylinderGeometry(0.28, 0.34, 0.78, 10);
      geometries.push(anchGeo);
      materials.push(qrMat, wifiMat);

      anchors
        .filter((a) => a.floorId === fl.id)
        .forEach((a) => {
          const [ax, az] = to3D(a.xM, a.yM);
          const am = new THREE.Mesh(anchGeo, a.anchorType === 'qr' ? qrMat : wifiMat);
          am.position.set(ax, 0.42, az);
          grp.add(am);
        });

      scene.add(grp);
      floorGroups.set(fl.levelCode, grp);
    });

    const verticalGroup = new THREE.Group();
    const elevShaftMat = new THREE.MeshStandardMaterial({
      color: 0x7719aa,
      emissive: 0x4b167a,
      emissiveIntensity: 0.5,
      transparent: true,
      opacity: 0.84,
    });
    const stairShaftMat = new THREE.MeshStandardMaterial({
      color: 0xb45309,
      emissive: 0x78350f,
      emissiveIntensity: 0.4,
      transparent: true,
      opacity: 0.8,
    });
    materials.push(elevShaftMat, stairShaftMat);
    scene.add(verticalGroup);

    const floorById = new Map(sortedFloors.map((f) => [f.id, f]));
    const rebuildVerticalShafts = (spreadFactor: number) => {
      while (verticalGroup.children.length > 0) {
        const c = verticalGroup.children.pop();
        if (c instanceof THREE.Mesh) c.geometry.dispose();
      }
      edges.forEach((e) => {
        const a = nodeById.get(e.fromNodeId);
        const b = nodeById.get(e.toNodeId);
        if (!a || !b || a.floorId === b.floorId) return;
        const flA = floorById.get(a.floorId);
        const flB = floorById.get(b.floorId);
        if (!flA || !flB) return;
        const idxA = floorOrderMap.get(a.floorId) ?? 0;
        const idxB = floorOrderMap.get(b.floorId) ?? 0;
        const [ax, az] = to3D(a.xM, a.yM);
        const [bx, bz] = to3D(b.xM, b.yM);
        const pA = new THREE.Vector3(ax, computeFloorY(flA, idxA, spreadFactor) + 0.3, az);
        const pB = new THREE.Vector3(bx, computeFloorY(flB, idxB, spreadFactor) + 0.3, bz);
        if (pA.distanceTo(pB) < 0.05) return;
        const curve = new THREE.LineCurve3(pA, pB);
        const mat = e.edgeType === 'stairs' ? stairShaftMat : elevShaftMat;
        verticalGroup.add(new THREE.Mesh(new THREE.TubeGeometry(curve, 1, 0.24, 8, false), mat));
      });
    };
    rebuildVerticalShafts(explodedRef.current ? 1.65 : 1.0);

    const fleetGroup = new THREE.Group();
    const devConeGeo = new THREE.ConeGeometry(0.75, 1.9, 12);
    // Rotate +Y cone tip to -Z so 0 deg points North (-Y on 2D map) and rotation.y = -headingRad turns clockwise toward East (+X)
    devConeGeo.rotateX(-Math.PI / 2);
    const devMat = new THREE.MeshStandardMaterial({color: 0x7719aa, emissive: 0x5c1485, emissiveIntensity: 0.6});
    geometries.push(devConeGeo);
    materials.push(devMat);
    scene.add(fleetGroup);

    const deviceMeshes = new Map<string, THREE.Mesh>();
    let spreadCurrent = explodedRef.current ? 1.65 : 1.0;
    let lastResetSeen = resetCamSignalRef.current;
    let rafId = 0;
    let timeoutId = 0;
    let disposed = false;
    const clock = new THREE.Clock();

    const animate = () => {
      if (disposed) return;
      const dt = Math.min(clock.getDelta(), 0.1);
      const targetSpread = explodedRef.current ? 1.65 : 1.0;
      const prevSpread = spreadCurrent;
      spreadCurrent = THREE.MathUtils.damp(spreadCurrent, targetSpread, 6, dt);

      if (resetCamSignalRef.current !== lastResetSeen) {
        lastResetSeen = resetCamSignalRef.current;
        camera.position.copy(defaultCamPos);
        controls.target.copy(defaultTarget);
      }

      cadPlaneMeshes.forEach((m) => {
        m.visible = showCadRef.current;
      });

      sortedFloors.forEach((fl, idx) => {
        const grp = floorGroups.get(fl.levelCode);
        if (!grp) return;
        grp.visible = showAllFloors || fl.levelCode === activeFloorRef.current;
        grp.position.y = computeFloorY(fl, idx, spreadCurrent);
      });
      if (Math.abs(spreadCurrent - prevSpread) > 0.008) rebuildVerticalShafts(spreadCurrent);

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
        const fIdx = sortedFloors.findIndex((f) => f.levelCode === d.floorCode);
        const fl = fIdx >= 0 ? sortedFloors[fIdx] : sortedFloors[0];
        const fy = (fl ? computeFloorY(fl, Math.max(0, fIdx), spreadCurrent) : 0) + 1.15;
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
        timeoutId = window.setTimeout(() => {
          if (!disposed) rafId = requestAnimationFrame(animate);
        }, 70);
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
      window.clearTimeout(timeoutId);
      ro.disconnect();
      controls.dispose();
      geometries.forEach((g) => g.dispose());
      textures.forEach((t) => t.dispose());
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
      </div>

      <div className="absolute bottom-3 left-1/2 -translate-x-1/2 z-10 flex flex-col items-center gap-1.5 max-w-[94%]">
        <button
          type="button"
          onClick={() => setHudOpen((v) => !v)}
          className="px-2.5 py-0.5 rounded-full bg-white/95 border border-[#D4D4D8] text-[10px] font-semibold text-[#4A4D55] hover:bg-white cursor-pointer shadow-xs"
        >
          {hudOpen ? '▾ Hide 3D Controls' : '▴ Show 3D Controls'}
        </button>

        {hudOpen && (
          <div className="flex flex-wrap items-center justify-center gap-1.5 bg-white/95 border border-[#E0E0E0] rounded-xl p-1.5 shadow-sm">
            <button
              type="button"
              onClick={() => setExploded((v) => !v)}
              className="px-2.5 py-1 rounded-lg bg-[#E8DDF7] border border-[#D3BEEB] text-xs font-semibold text-[#6B2D9E] hover:bg-[#D9C8F0] transition-colors cursor-pointer"
            >
              {exploded ? 'Collapse Stack' : 'Explode Floors'}
            </button>
            <button
              type="button"
              onClick={() => setShowCadOverlay((v) => !v)}
              className="px-2.5 py-1 rounded-lg border text-xs font-semibold transition-colors cursor-pointer"
              style={{
                backgroundColor: showCadOverlay ? '#F5F0FC' : '#FFFFFF',
                borderColor: showCadOverlay ? '#C7A9E8' : '#E0E0E0',
                color: showCadOverlay ? '#6B2D9E' : '#4A4D55',
              }}
            >
              {showCadOverlay ? 'CAD Plan: On' : 'CAD Plan: Off'}
            </button>
            <button
              type="button"
              onClick={() => {
                resetCamSignalRef.current += 1;
              }}
              className="px-2.5 py-1 rounded-lg bg-white border border-[#E0E0E0] text-xs font-medium text-[#4A4D55] hover:bg-[#F5F5F7] cursor-pointer"
            >
              Reset View
            </button>
            {onSelectFloorCode && (
              <div className="flex items-center gap-1 pl-1 border-l border-[#E0E0E0]">
                {floors.map((f) => {
                  const active = f.levelCode === activeFloorCode;
                  return (
                    <button
                      key={f.id}
                      type="button"
                      onClick={() => onSelectFloorCode(f.levelCode)}
                      className="px-2 py-1 rounded-lg text-xs font-semibold cursor-pointer transition-colors"
                      style={{backgroundColor: active ? '#6B2D9E' : 'transparent', color: active ? '#FFFFFF' : '#4A4D55'}}
                    >
                      {f.levelCode} ({f.elevationM.toFixed(1)}m)
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}
