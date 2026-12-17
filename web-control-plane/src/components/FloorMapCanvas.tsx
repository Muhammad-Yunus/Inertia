import {useEffect, useMemo, useRef, useState} from 'react';
import {tokens} from '@fluentui/react-components';
import {APIProvider, Map as GoogleMap} from '@vis.gl/react-google-maps';
import type {Anchor, Building, Device, Floor, NavEdge, NavNode, Point2D, WallPolygon} from '../types/ips';
import {IPS_TOKENS} from '../theme/fluentPurpleTheme';
import {getFloorCadSize, pxToWorld, worldToPx} from '../utils/helmert';

export type StudioTool = 'select' | 'helmert' | 'wall' | 'graph' | 'anchor';

interface FloorMapCanvasProps {
  mode: 'studio' | 'fleet';
  building: Building;
  floor: Floor;
  floors?: Floor[];
  walls: WallPolygon[];
  nodes: NavNode[];
  edges: NavEdge[];
  anchors: Anchor[];
  devices?: Device[];
  selectedNodeId?: string | null;
  selectedAnchorId?: string | null;
  selectedWallId?: string | null;
  selectedDeviceCode?: string | null;
  activeTool?: StudioTool;
  pendingWallPoints?: Point2D[];
  pendingConnectFromId?: string | null;
  helmertPoints?: {p1: Point2D; p2: Point2D};
  layers: {walls: boolean; graph: boolean; anchors: boolean; map: boolean};
  onSelectNode?: (node: NavNode) => void;
  onSelectAnchor?: (anchor: Anchor) => void;
  onSelectWall?: (wall: WallPolygon) => void;
  onSelectDevice?: (device: Device) => void;
  onCanvasClickMeters?: (pt: Point2D, px: Point2D) => void;
  onFinishWallPolygon?: () => void;
}

const GOOGLE_MAPS_KEY =
  (import.meta.env.GMAPS_API_KEY as string | undefined) ||
  (import.meta.env.VITE_GOOGLE_MAPS_API_KEY as string | undefined) ||
  '';

export function FloorMapCanvas({
  mode,
  building,
  floor,
  floors = [],
  walls,
  nodes,
  edges,
  anchors,
  devices = [],
  selectedNodeId,
  selectedAnchorId,
  selectedWallId,
  selectedDeviceCode,
  activeTool = 'select',
  pendingWallPoints = [],
  pendingConnectFromId,
  helmertPoints,
  layers,
  onSelectNode,
  onSelectAnchor,
  onSelectWall,
  onSelectDevice,
  onCanvasClickMeters,
  onFinishWallPolygon,
}: FloorMapCanvasProps) {
  const [zoom, setZoom] = useState(1);
  const [viewportSize, setViewportSize] = useState({width: 820, height: 520});
  const viewportRef = useRef<HTMLDivElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const svgRef = useRef<SVGSVGElement | null>(null);

  const {widthPx: cadW, heightPx: cadH} = getFloorCadSize(floor);

  useEffect(() => {
    setZoom(1);
  }, [floor.id, building.id]);

  useEffect(() => {
    const el = viewportRef.current;
    if (!el) return;
    const updateSize = () => {
      // Reserve p-5 (20px * 2 = 40px) padding around the stage
      const w = Math.max(200, el.clientWidth - 40);
      const h = Math.max(160, el.clientHeight - 40);
      setViewportSize({width: w, height: h});
    };
    updateSize();
    const ro = new ResizeObserver(updateSize);
    ro.observe(el);
    return () => ro.disconnect();
  }, [cadW, cadH]);

  const stageSize = useMemo(() => {
    const maxW = Math.min(viewportSize.width * 0.96, 920);
    const maxH = viewportSize.height;
    const aspect = cadW / Math.max(1, cadH);
    let w = maxW;
    let h = w / aspect;
    if (h > maxH) {
      h = maxH;
      w = h * aspect;
    }
    return {width: Math.max(160, Math.round(w)), height: Math.max(120, Math.round(h))};
  }, [viewportSize, cadW, cadH]);

  const scaleMeters = 10;
  const hScale = floor.helmertScale > 0 && Number.isFinite(floor.helmertScale) ? floor.helmertScale : 0.1;
  const metersPerSvgWidth = cadW * hScale;
  const scaleBarPx = Math.max(24, Math.min(240, Math.round((scaleMeters / metersPerSvgWidth) * stageSize.width * zoom)));

  const floorNodes = useMemo(() => nodes.filter((n) => n.floorId === floor.id), [nodes, floor.id]);
  const nodeMap = useMemo(() => new Map(floorNodes.map((n) => [n.id, n])), [floorNodes]);
  const allNodeMap = useMemo(() => new Map(nodes.map((n) => [n.id, n])), [nodes]);
  const floorById = useMemo(() => new Map(floors.map((f) => [f.id, f])), [floors]);

  const floorEdges = useMemo(
    () => edges.filter((e) => nodeMap.has(e.fromNodeId) && nodeMap.has(e.toNodeId)),
    [edges, nodeMap],
  );
  const floorWalls = useMemo(() => walls.filter((w) => w.floorId === floor.id), [walls, floor.id]);
  const floorAnchors = useMemo(() => anchors.filter((a) => a.floorId === floor.id), [anchors, floor.id]);
  const floorDevices = useMemo(
    () => devices.filter((d) => d.floorCode === floor.levelCode && d.status === 'transmitting'),
    [devices, floor.levelCode],
  );

  const edgeCounts = useMemo(() => {
    const counts = new Map<string, number>();
    for (const e of edges) {
      counts.set(e.fromNodeId, (counts.get(e.fromNodeId) || 0) + 1);
      counts.set(e.toNodeId, (counts.get(e.toNodeId) || 0) + 1);
    }
    return counts;
  }, [edges]);

  // Cross-floor connector badges per node on this floor
  const crossFloorLinksByNode = useMemo(() => {
    const map = new Map<string, string[]>();
    for (const e of edges) {
      const a = allNodeMap.get(e.fromNodeId);
      const b = allNodeMap.get(e.toNodeId);
      if (!a || !b || a.floorId === b.floorId) continue;
      if (a.floorId === floor.id) {
        const targetCode = floorById.get(b.floorId)?.levelCode || '?';
        const list = map.get(a.id) || [];
        if (!list.includes(targetCode)) list.push(targetCode);
        map.set(a.id, list);
      } else if (b.floorId === floor.id && e.bidirectional) {
        const targetCode = floorById.get(a.floorId)?.levelCode || '?';
        const list = map.get(b.id) || [];
        if (!list.includes(targetCode)) list.push(targetCode);
        map.set(b.id, list);
      }
    }
    return map;
  }, [edges, allNodeMap, floorById, floor.id]);

  const toPx = (xM: number, yM: number) => worldToPx({x: xM, y: yM}, floor);

  const handleSvgClick = (e: React.MouseEvent<SVGSVGElement>) => {
    if (!onCanvasClickMeters || !svgRef.current) return;
    const rect = svgRef.current.getBoundingClientRect();
    if (!Number.isFinite(rect.width) || !Number.isFinite(rect.height) || rect.width <= 0 || rect.height <= 0) {
      return;
    }
    const pxX = ((e.clientX - rect.left) / rect.width) * cadW;
    const pxY = ((e.clientY - rect.top) / rect.height) * cadH;
    const worldPt = pxToWorld({x: pxX, y: pxY}, floor);
    onCanvasClickMeters(worldPt, {x: Math.round(pxX), y: Math.round(pxY)});
  };

  return (
    <div
      className="relative w-full h-full overflow-hidden rounded-lg bg-[#F2F3F5] select-none"
      style={{border: `1px solid ${tokens.colorNeutralStroke2}`}}
    >
      {layers.map && (
        <div className="absolute inset-0 pointer-events-none">
          {GOOGLE_MAPS_KEY ? (
            <APIProvider apiKey={GOOGLE_MAPS_KEY}>
              <GoogleMap
                defaultCenter={{lat: building.originLat, lng: building.originLng}}
                defaultZoom={19}
                disableDefaultUI
                gestureHandling="none"
                internalUsageAttributionIds={['gmp_mcp_codeassist_v1_aistudio']}
                style={{width: '100%', height: '100%', opacity: 0.45}}
              />
            </APIProvider>
          ) : (
            <svg className="w-full h-full" viewBox="0 0 1200 760" preserveAspectRatio="xMidYMid slice">
              <defs>
                <pattern id="metricGrid" width="40" height="40" patternUnits="userSpaceOnUse">
                  <path d="M 40 0 L 0 0 0 40" fill="none" stroke="#E2E4E9" strokeWidth="1" />
                </pattern>
              </defs>
              <rect width="1200" height="760" fill="#F4F5F7" />
              <rect width="1200" height="760" fill="url(#metricGrid)" />
              <text x="16" y="742" fontSize="11" fill="#6E717A" fontFamily="monospace">
                Georeference Origin: {building.originLat.toFixed(6)}, {building.originLng.toFixed(6)} · CAD {cadW}×{cadH}px · Scale {hScale.toFixed(4)} m/px · GMAPS_API_KEY unset (Metric Grid)
              </text>
            </svg>
          )}
        </div>
      )}

      {mode === 'studio' && (
        <div
          className="absolute top-3 left-3 z-20 px-3 py-1.5 rounded-md text-xs font-semibold flex items-center gap-2"
          style={{
            backgroundColor: 'rgba(255, 255, 255, 0.96)',
            border: `1px solid ${tokens.colorNeutralStroke2}`,
            boxShadow: tokens.shadow4,
            color: tokens.colorNeutralForeground1,
          }}
        >
          <span>{floor.name}</span>
          <span className="text-[10px] font-mono tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
            {floor.elevationM.toFixed(1)}m · {floor.baselinePressureHpa.toFixed(1)} hPa
          </span>
        </div>
      )}

      <div ref={viewportRef} className="relative z-10 w-full h-full overflow-auto flex p-5">
        <div
          ref={stageRef}
          className="relative m-auto shrink-0 transition-[width,height] duration-150 ease-out rounded-md overflow-hidden bg-white"
          style={{
            width: `${Math.round(stageSize.width * zoom)}px`,
            height: `${Math.round(stageSize.height * zoom)}px`,
            boxShadow: tokens.shadow8,
            border: `1px solid ${tokens.colorNeutralStroke2}`,
          }}
        >
          {floor.cadAssetUrl && (
            <img
              src={floor.cadAssetUrl}
              alt={`${floor.name} CAD floor plan`}
              className="absolute inset-0 w-full h-full object-fill pointer-events-none"
            />
          )}

          <svg
            ref={svgRef}
            viewBox={`0 0 ${cadW} ${cadH}`}
            preserveAspectRatio="none"
            className={`absolute inset-0 w-full h-full ${
              activeTool !== 'select' && mode === 'studio' ? 'cursor-crosshair' : 'cursor-default'
            }`}
            onClick={handleSvgClick}
            onDoubleClick={(e) => {
              if (mode === 'studio' && activeTool === 'wall' && pendingWallPoints.length >= 3) {
                e.stopPropagation();
                onFinishWallPolygon?.();
              }
            }}
          >
            <defs>
              <marker id="navArrow" viewBox="0 0 10 10" refX="7" refY="5" markerWidth="4.5" markerHeight="4.5" orient="auto-start-reverse">
                <path d="M 0 1.5 L 8 5 L 0 8.5 z" fill={IPS_TOKENS.brandPrimary} />
              </marker>
            </defs>

            {layers.graph &&
              floorEdges.map((edge) => {
                const a = nodeMap.get(edge.fromNodeId);
                const b = nodeMap.get(edge.toNodeId);
                if (!a || !b) return null;
                const p1 = toPx(a.xM, a.yM);
                const p2 = toPx(b.xM, b.yM);
                return (
                  <line
                    key={`halo-${edge.id}`}
                    x1={p1.x}
                    y1={p1.y}
                    x2={p2.x}
                    y2={p2.y}
                    stroke="rgba(168, 128, 224, 0.16)"
                    strokeWidth={mode === 'studio' ? (22 * cadW) / 760 : (14 * cadW) / 760}
                    strokeLinecap="round"
                  />
                );
              })}

            {layers.walls &&
              floorWalls.map((wall) => {
                const ptsStr = wall.points
                  .map((pt) => {
                    const p = toPx(pt.x, pt.y);
                    return `${p.x},${p.y}`;
                  })
                  .join(' ');
                const isSelected = wall.id === selectedWallId;
                const cx = wall.points.reduce((acc, p) => acc + p.x, 0) / Math.max(1, wall.points.length);
                const cy = wall.points.reduce((acc, p) => acc + p.y, 0) / Math.max(1, wall.points.length);
                const cPx = toPx(cx, cy);
                return (
                  <g
                    key={wall.id}
                    onClick={(e) => {
                      if (mode !== 'studio' || activeTool === 'wall') return;
                      e.stopPropagation();
                      onSelectWall?.(wall);
                    }}
                    className={mode === 'studio' ? 'cursor-pointer' : undefined}
                  >
                    <polygon
                      points={ptsStr}
                      fill={isSelected ? 'rgba(209, 52, 56, 0.36)' : IPS_TOKENS.wallRedFill}
                      stroke={isSelected ? '#A81C2C' : IPS_TOKENS.wallRedStroke}
                      strokeWidth={isSelected ? 2 : 1.2}
                    />
                    {mode === 'studio' && isSelected && (
                      <g transform={`translate(${cPx.x}, ${cPx.y})`}>
                        <rect x="-44" y="-9" width="88" height="18" rx="4" fill={IPS_TOKENS.wallChipBg} stroke="#E7A7AE" strokeWidth="0.9" />
                        <text x="0" y="3" textAnchor="middle" fontSize="8.5" fontWeight="600" fill="#A32C3B">
                          {wall.label.slice(0, 15)}
                        </text>
                      </g>
                    )}
                  </g>
                );
              })}

            {mode === 'studio' && activeTool === 'wall' && pendingWallPoints.length > 0 && (
              <g>
                <polyline
                  fill="rgba(209,52,56,0.18)"
                  stroke="#B42318"
                  strokeWidth="1.6"
                  strokeDasharray="4 3"
                  points={pendingWallPoints
                    .map((p) => {
                      const px = toPx(p.x, p.y);
                      return `${px.x},${px.y}`;
                    })
                    .join(' ')}
                />
                {pendingWallPoints.map((p, idx) => {
                  const px = toPx(p.x, p.y);
                  const isFirst = idx === 0 && pendingWallPoints.length >= 3;
                  return (
                    <circle
                      key={idx}
                      cx={px.x}
                      cy={px.y}
                      r={isFirst ? 6 : 4}
                      fill={isFirst ? '#6B2D9E' : '#B42318'}
                      stroke="#FFFFFF"
                      strokeWidth="1.2"
                      onClick={
                        isFirst
                          ? (ev) => {
                              ev.stopPropagation();
                              onFinishWallPolygon?.();
                            }
                          : undefined
                      }
                    />
                  );
                })}
              </g>
            )}

            {layers.graph &&
              floorEdges.map((edge) => {
                const a = nodeMap.get(edge.fromNodeId);
                const b = nodeMap.get(edge.toNodeId);
                if (!a || !b) return null;
                const p1 = toPx(a.xM, a.yM);
                const p2 = toPx(b.xM, b.yM);
                return (
                  <line
                    key={edge.id}
                    x1={p1.x}
                    y1={p1.y}
                    x2={p2.x}
                    y2={p2.y}
                    stroke={IPS_TOKENS.brandPrimary}
                    strokeWidth={mode === 'studio' ? 2.1 : 1.4}
                    strokeDasharray={mode === 'fleet' || !edge.bidirectional ? '5 4' : undefined}
                    strokeOpacity={mode === 'fleet' ? 0.72 : 0.92}
                    markerEnd={mode === 'studio' && !edge.bidirectional ? 'url(#navArrow)' : undefined}
                  />
                );
              })}

            {layers.graph &&
              mode === 'studio' &&
              floorNodes.map((node) => {
                const p = toPx(node.xM, node.yM);
                const isSelected = node.id === selectedNodeId || node.id === pendingConnectFromId;
                const deg = edgeCounts.get(node.id) || 0;
                const crossTargets = crossFloorLinksByNode.get(node.id) || [];
                const isConnector = node.nodeType === 'elevator' || node.nodeType === 'stairs';
                const isDestination = node.nodeType === 'room' || node.nodeType === 'entrance';
                const fillColor = isConnector
                  ? '#4A1878'
                  : isDestination
                    ? '#1A7F3C'
                    : IPS_TOKENS.brandPrimary;

                return (
                  <g
                    key={node.id}
                    transform={`translate(${p.x}, ${p.y})`}
                    onClick={(e) => {
                      e.stopPropagation();
                      onSelectNode?.(node);
                    }}
                    className="cursor-pointer"
                  >
                    {isSelected && (
                      <circle r="11.5" fill="rgba(119, 25, 170, 0.2)" stroke={IPS_TOKENS.brandVibrant} strokeWidth="1.3" />
                    )}
                    {isConnector ? (
                      <rect
                        x="-5.5"
                        y="-5.5"
                        width="11"
                        height="11"
                        rx="2.5"
                        fill={fillColor}
                        stroke="#FFFFFF"
                        strokeWidth="1.4"
                      />
                    ) : (
                      <circle
                        r={isSelected ? 6.2 : deg >= 3 || isDestination ? 5.2 : 4.2}
                        fill={fillColor}
                        stroke="#FFFFFF"
                        strokeWidth="1.4"
                      />
                    )}
                    {crossTargets.length > 0 && (
                      <g transform="translate(0, -14)">
                        <rect
                          x="-22"
                          y="-7"
                          width="44"
                          height="13"
                          rx="3.5"
                          fill="#4A1878"
                          stroke="#FFFFFF"
                          strokeWidth="0.8"
                        />
                        <text x="0" y="2.2" textAnchor="middle" fontSize="7.5" fontWeight="700" fill="#FFFFFF">
                          ↕ {crossTargets.join(',')}
                        </text>
                      </g>
                    )}
                  </g>
                );
              })}

            {mode === 'studio' && activeTool === 'helmert' && (
              <g>
                {[
                  {
                    label: 'P1',
                    x: helmertPoints?.p1.x ?? floor.refP1PxX,
                    y: helmertPoints?.p1.y ?? floor.refP1PxY,
                  },
                  {
                    label: 'P2',
                    x: helmertPoints?.p2.x ?? floor.refP2PxX,
                    y: helmertPoints?.p2.y ?? floor.refP2PxY,
                  },
                ].map((pt) => (
                  <g key={pt.label} transform={`translate(${pt.x}, ${pt.y})`}>
                    <circle r="11" fill="rgba(119,25,170,0.16)" stroke={IPS_TOKENS.brandVibrant} strokeWidth="1.6" />
                    <circle r="3.5" fill={IPS_TOKENS.brandVibrant} />
                    <rect x="10" y="-10" width="24" height="16" rx="4" fill="#6B2D9E" />
                    <text x="22" y="1" textAnchor="middle" fontSize="9" fontWeight="700" fill="#FFFFFF">
                      {pt.label}
                    </text>
                  </g>
                ))}
              </g>
            )}

            {layers.anchors &&
              floorAnchors.map((anch) => {
                const p = toPx(anch.xM, anch.yM);
                const selected = anch.id === selectedAnchorId;
                return (
                  <g
                    key={anch.id}
                    transform={`translate(${p.x}, ${p.y})`}
                    onClick={(e) => {
                      if (mode !== 'studio') return;
                      e.stopPropagation();
                      onSelectAnchor?.(anch);
                    }}
                    className={mode === 'studio' ? 'cursor-pointer' : undefined}
                  >
                    {anch.anchorType === 'qr' ? (
                      <>
                        <rect
                          x="-7"
                          y="-7"
                          width="14"
                          height="14"
                          rx="2.5"
                          fill="#FFFFFF"
                          stroke={selected ? IPS_TOKENS.brandVibrant : '#3A3D45'}
                          strokeWidth={selected ? 2 : 1.1}
                        />
                        <rect x="-4.5" y="-4.5" width="3.5" height="3.5" fill="#25282E" />
                        <rect x="1" y="-4.5" width="3.5" height="3.5" fill="#25282E" />
                        <rect x="-4.5" y="1" width="3.5" height="3.5" fill="#25282E" />
                        <rect x="1.5" y="1.5" width="2.5" height="2.5" fill={IPS_TOKENS.brandVibrant} />
                        <g transform="translate(0, 17)">
                          <rect
                            x="-28"
                            y="-7"
                            width="56"
                            height="14"
                            rx="3"
                            fill={IPS_TOKENS.qrBadgeBg}
                            stroke={IPS_TOKENS.qrBadgeBorder}
                            strokeWidth="0.8"
                          />
                          <text x="0" y="3" textAnchor="middle" fontSize="8" fontWeight="600" fill="#4B421B">
                            {anch.code}
                          </text>
                        </g>
                      </>
                    ) : (
                      <>
                        <circle
                          r="9"
                          fill="#FFFFFF"
                          fillOpacity="0.92"
                          stroke={selected ? IPS_TOKENS.brandVibrant : '#5C5E66'}
                          strokeWidth={selected ? 2 : 1}
                        />
                        <path
                          d="M -4 -1 A 6 6 0 0 1 4 -1 M -2.5 1.5 A 3.5 3.5 0 0 1 2.5 1.5"
                          fill="none"
                          stroke="#2B2D33"
                          strokeWidth="1.4"
                          strokeLinecap="round"
                        />
                        <circle cx="0" cy="4" r="1.2" fill={IPS_TOKENS.brandVibrant} />
                        {mode === 'studio' && (
                          <g transform="translate(0, 17)">
                            <rect
                              x="-24"
                              y="-7"
                              width="48"
                              height="14"
                              rx="3"
                              fill={IPS_TOKENS.qrBadgeBg}
                              stroke={IPS_TOKENS.qrBadgeBorder}
                              strokeWidth="0.8"
                            />
                            <text x="0" y="3" textAnchor="middle" fontSize="8" fontWeight="600" fill="#4B421B">
                              {anch.code}
                            </text>
                          </g>
                        )}
                      </>
                    )}
                  </g>
                );
              })}

            {mode === 'fleet' &&
              floorDevices.map((dev) => {
                const pos = toPx(dev.xM, dev.yM);
                const isSel = dev.deviceCode === selectedDeviceCode;
                const rad = (dev.headingDeg * Math.PI) / 180;
                const coneLen = 36;
                const spread = 0.44;
                const x1 = pos.x + Math.sin(rad - spread) * coneLen;
                const y1 = pos.y - Math.cos(rad - spread) * coneLen;
                const x2 = pos.x + Math.sin(rad + spread) * coneLen;
                const y2 = pos.y - Math.cos(rad + spread) * coneLen;

                return (
                  <g
                    key={dev.deviceCode}
                    onClick={(e) => {
                      e.stopPropagation();
                      onSelectDevice?.(dev);
                    }}
                    className="cursor-pointer"
                  >
                    {(dev.particles || []).map((pt, idx) => {
                      const pp = toPx(pt.x, pt.y);
                      return (
                        <circle
                          key={idx}
                          cx={pp.x}
                          cy={pp.y}
                          r={idx % 3 === 0 ? 1.4 : 1.0}
                          fill="#8B48C7"
                          fillOpacity={0.35 + (idx % 5) * 0.08}
                        />
                      );
                    })}
                    <path d={`M ${pos.x} ${pos.y} L ${x1} ${y1} A ${coneLen} ${coneLen} 0 0 1 ${x2} ${y2} Z`} fill="rgba(119, 25, 170, 0.25)" />
                    {isSel && (
                      <circle cx={pos.x} cy={pos.y} r="11" fill="rgba(119, 25, 170, 0.18)" stroke={IPS_TOKENS.brandVibrant} strokeWidth="1.5" />
                    )}
                    <circle cx={pos.x} cy={pos.y} r={isSel ? 6 : 5} fill={IPS_TOKENS.brandVibrant} stroke="#FFFFFF" strokeWidth="1.8" />
                    <g transform={`translate(${pos.x}, ${pos.y + 18})`}>
                      <rect
                        x={dev.displayName.length > 8 ? -42 : -22}
                        y="-8"
                        width={dev.displayName.length > 8 ? 84 : 44}
                        height="16"
                        rx="4"
                        fill={isSel ? IPS_TOKENS.lavenderSoft : '#FFFFFF'}
                        stroke={isSel ? '#A67CE0' : '#D2D5DC'}
                        strokeWidth="0.9"
                      />
                      <text x="0" y="2.8" textAnchor="middle" fontSize="8.5" fontWeight="600" fill={isSel ? '#4B167A' : '#242424'}>
                        {dev.displayName}
                      </text>
                    </g>
                  </g>
                );
              })}
          </svg>
        </div>
      </div>

      <div className="absolute bottom-10 right-3 z-20 flex flex-col items-end gap-2">
        <div
          className="flex flex-col rounded-md overflow-hidden"
          style={{
            backgroundColor: 'rgba(255, 255, 255, 0.96)',
            border: `1px solid ${tokens.colorNeutralStroke2}`,
            boxShadow: tokens.shadow4,
          }}
        >
          <button
            type="button"
            onClick={() => setZoom((z) => Math.min(2.2, Number((z + 0.15).toFixed(2))))}
            className="w-8 h-8 flex items-center justify-center text-sm font-semibold text-[#242424] hover:bg-[#F5F5F5] border-b border-[#E0E0E0] cursor-pointer"
            aria-label="Zoom in"
          >
            +
          </button>
          <button
            type="button"
            onClick={() => setZoom((z) => Math.max(0.75, Number((z - 0.15).toFixed(2))))}
            className="w-8 h-8 flex items-center justify-center text-sm font-semibold text-[#242424] hover:bg-[#F5F5F5] border-b border-[#E0E0E0] cursor-pointer"
            aria-label="Zoom out"
          >
            −
          </button>
          {mode === 'studio' && (
            <button
              type="button"
              onClick={() => setZoom(1)}
              className="w-8 h-8 flex items-center justify-center text-xs font-bold text-[#6B2D9E] hover:bg-[#F8F4FC] cursor-pointer"
              title="Reset view"
              aria-label="Reset zoom"
            >
              ▲
            </button>
          )}
        </div>
      </div>

      <div
        className="absolute bottom-10 right-14 z-20 px-2.5 py-1 rounded-md text-[10px] font-medium flex flex-col gap-0.5"
        style={{
          backgroundColor: 'rgba(255, 255, 255, 0.94)',
          border: `1px solid ${tokens.colorNeutralStroke2}`,
          boxShadow: tokens.shadow2,
          color: tokens.colorNeutralForeground2,
        }}
      >
        <span className="tabular-nums">{scaleMeters} m</span>
        <div className="h-1 border-b-2 border-l-2 border-r-2 border-[#424242]" style={{width: scaleBarPx}} />
      </div>
    </div>
  );
}
