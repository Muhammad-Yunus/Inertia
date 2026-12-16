import {useEffect, useMemo, useRef, useState, type MouseEvent} from 'react';
import {
  Button,
  Divider,
  Dropdown,
  Input,
  Label,
  MessageBar,
  MessageBarActions,
  MessageBarBody,
  Option,
  ToggleButton,
  Toolbar,
  Tooltip,
  tokens,
} from '@fluentui/react-components';
import {
  ArrowUpload24Regular,
  CheckmarkCircle24Regular,
  Cube24Regular,
  Dismiss24Regular,
  Info24Regular,
  Layer24Regular,
  Map24Regular,
  Pin24Regular,
  QrCode24Regular,
  Share24Regular,
  ShapeIntersect24Regular,
} from '@fluentui/react-icons';
import {Anchor as AnchorIcon} from 'lucide-react';
import {ipsApi} from '../api/client';
import {Floor3DExtruder} from '../components/Floor3DExtruder';
import {FloorMapCanvas, type StudioTool} from '../components/FloorMapCanvas';
import {FLUENT_SURFACES, IPS_TOKENS} from '../theme/fluentPurpleTheme';
import type {Anchor, BuildingBundle, GraphValidationReport, NavNode, Point2D, WallPolygon} from '../types/ips';

interface MapStudioPageProps {
  bundle: BuildingBundle;
  onRefreshBundle: () => Promise<void>;
}

const COMPACT_INPUT_STYLE = {minWidth: 0, width: '100%'} as const;
const COMPACT_NATIVE_INPUT_PROPS = {style: {minWidth: 0, width: '100%'}} as const;
const COMPACT_INPUT_ROOT_PROPS = {
  onMouseDown: (e: MouseEvent<HTMLSpanElement>) => {
    const input = e.currentTarget.querySelector('input');
    if (input && e.target !== input) {
      e.preventDefault();
      input.focus();
    }
  },
} as const;

function computeHelmertPreview(
  p1Px: Point2D,
  p1Wx: number,
  p1Wy: number,
  p2Px: Point2D,
  p2Wx: number,
  p2Wy: number,
): {scale: number; rotationDeg: number; accuracyM: number} | null {
  if (![p1Px.x, p1Px.y, p1Wx, p1Wy, p2Px.x, p2Px.y, p2Wx, p2Wy].every(Number.isFinite)) {
    return null;
  }
  const dxPx = p2Px.x - p1Px.x;
  const dyPx = p2Px.y - p1Px.y;
  const distPx = Math.hypot(dxPx, dyPx);
  const dxW = p2Wx - p1Wx;
  const dyW = p2Wy - p1Wy;
  const distW = Math.hypot(dxW, dyW);
  if (distPx < 1 || distW < 0.01) return null;

  const scale = distW / distPx;
  const rotRad = Math.atan2(dyW, dxW) - Math.atan2(dyPx, dxPx);
  const rotDeg = ((rotRad * 180) / Math.PI + 360) % 360;
  return {
    scale: Math.round(scale * 10000) / 10000,
    rotationDeg: Math.round(rotDeg * 100) / 100,
    accuracyM: Math.max(0.05, Math.round(scale * 3.5 * 100) / 100),
  };
}

export function MapStudioPage({bundle, onRefreshBundle}: MapStudioPageProps) {
  const [activeFloorCode, setActiveFloorCode] = useState<string>(
    bundle.floors[bundle.floors.length - 1]?.levelCode || '2F',
  );
  const [view3D, setView3D] = useState(false);
  const [activeTool, setActiveTool] = useState<StudioTool>('graph');
  const [layers, setLayers] = useState({walls: true, graph: true, anchors: true, map: true});

  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedAnchorId, setSelectedAnchorId] = useState<string | null>(null);
  const [selectedWallId, setSelectedWallId] = useState<string | null>(null);
  const [pendingWallPts, setPendingWallPts] = useState<Point2D[]>([]);
  const [pendingConnectFromId, setPendingConnectFromId] = useState<string | null>(null);

  const [validationReport, setValidationReport] = useState<GraphValidationReport | null>(null);
  const [bannerMsg, setBannerMsg] = useState<string>('');
  const [saving, setSaving] = useState(false);
  const cadInputRef = useRef<HTMLInputElement | null>(null);

  const activeFloor = useMemo(
    () => bundle.floors.find((f) => f.levelCode === activeFloorCode) || bundle.floors[0],
    [bundle.floors, activeFloorCode],
  );

  const [p1Wx, setP1Wx] = useState('14.00');
  const [p1Wy, setP1Wy] = useState('14.00');
  const [p2Wx, setP2Wx] = useState('62.00');
  const [p2Wy, setP2Wy] = useState('32.00');
  const [p1Px, setP1Px] = useState<Point2D>({x: 140, y: 140});
  const [p2Px, setP2Px] = useState<Point2D>({x: 620, y: 320});
  const [helmertPickIdx, setHelmertPickIdx] = useState<1 | 2>(1);

  const helmertPreview = useMemo(() => {
    const x1 = Number.parseFloat(p1Wx);
    const y1 = Number.parseFloat(p1Wy);
    const x2 = Number.parseFloat(p2Wx);
    const y2 = Number.parseFloat(p2Wy);
    return computeHelmertPreview(p1Px, x1, y1, p2Px, x2, y2);
  }, [p1Px, p1Wx, p1Wy, p2Px, p2Wx, p2Wy]);

  useEffect(() => {
    if (!activeFloor) return;
    setP1Wx(activeFloor.refP1WorldX.toFixed(2));
    setP1Wy(activeFloor.refP1WorldY.toFixed(2));
    setP2Wx(activeFloor.refP2WorldX.toFixed(2));
    setP2Wy(activeFloor.refP2WorldY.toFixed(2));
    setP1Px({x: activeFloor.refP1PxX, y: activeFloor.refP1PxY});
    setP2Px({x: activeFloor.refP2PxX, y: activeFloor.refP2PxY});

    const floorNodes = bundle.nodes.filter((n) => n.floorId === activeFloor.id);
    const n248 = floorNodes.find((n) => n.code === 'N-248') || floorNodes[0];
    setSelectedNodeId(n248?.id ?? null);
    setSelectedAnchorId(null);
    setSelectedWallId(null);
  }, [activeFloor?.id]);

  const selectedNode: NavNode | undefined = useMemo(
    () => bundle.nodes.find((n) => n.id === selectedNodeId),
    [bundle.nodes, selectedNodeId],
  );
  const selectedAnchor: Anchor | undefined = useMemo(
    () => bundle.anchors.find((a) => a.id === selectedAnchorId),
    [bundle.anchors, selectedAnchorId],
  );
  const selectedWall: WallPolygon | undefined = useMemo(
    () => bundle.walls.find((w) => w.id === selectedWallId),
    [bundle.walls, selectedWallId],
  );

  const [nodeCode, setNodeCode] = useState('');
  const [nodeLabel, setNodeLabel] = useState('');
  const [nodeCost, setNodeCost] = useState('1.0');

  useEffect(() => {
    if (selectedNode) {
      setNodeCode(selectedNode.code);
      setNodeLabel(selectedNode.label);
      setNodeCost(selectedNode.baseCost.toFixed(1));
    }
  }, [selectedNode?.id]);

  const selectedNodeEdgeCount = useMemo(() => {
    if (!selectedNode) return 0;
    return bundle.edges.filter((e) => e.fromNodeId === selectedNode.id || e.toNodeId === selectedNode.id).length;
  }, [bundle.edges, selectedNode]);

  const floorWallCount = useMemo(
    () => bundle.walls.filter((w) => w.floorId === activeFloor?.id).length,
    [bundle.walls, activeFloor?.id],
  );

  const handleCanvasClickMeters = async (ptMeters: Point2D, ptPx: Point2D) => {
    if (!activeFloor) return;
    if (activeTool === 'helmert') {
      if (helmertPickIdx === 1) {
        setP1Px(ptPx);
        setHelmertPickIdx(2);
        setBannerMsg(`Reference Point 1 pinned at (${ptPx.x}, ${ptPx.y}) px. Click to place P2.`);
      } else {
        setP2Px(ptPx);
        setHelmertPickIdx(1);
        setBannerMsg(`Reference Point 2 pinned at (${ptPx.x}, ${ptPx.y}) px. Click Save Changes.`);
      }
      return;
    }

    if (activeTool === 'wall') {
      const next = [...pendingWallPts, ptMeters];
      if (next.length >= 4) {
        try {
          const created = await ipsApi.createWall(activeFloor.id, {label: `Wall-${floorWallCount + 1}`, points: next, bufferM: 0.4});
          setPendingWallPts([]);
          setSelectedWallId(created.id);
          setBannerMsg(`Added collision wall polygon ${created.label}.`);
          await onRefreshBundle();
        } catch (err) {
          setBannerMsg(err instanceof Error ? err.message : 'Failed creating wall');
        }
      } else {
        setPendingWallPts(next);
        setBannerMsg(`Wall Polygon: ${next.length}/4 vertices placed.`);
      }
      return;
    }

    if (activeTool === 'graph') {
      try {
        const res = await ipsApi.createNode(activeFloor.id, {
          xM: ptMeters.x,
          yM: ptMeters.y,
          nodeType: 'corridor',
          label: 'Corridor Waypoint',
          connectToNodeId: selectedNodeId || undefined,
          buildingId: bundle.building.id,
        });
        setSelectedNodeId(res.node.id);
        setSelectedAnchorId(null);
        setSelectedWallId(null);
        setBannerMsg(`Created node ${res.node.code} (${res.node.xM}m, ${res.node.yM}m).`);
        await onRefreshBundle();
      } catch (err) {
        setBannerMsg(err instanceof Error ? err.message : 'Failed creating node');
      }
      return;
    }

    if (activeTool === 'anchor') {
      try {
        const anch = await ipsApi.createAnchor(activeFloor.id, {
          anchorType: 'qr',
          xM: ptMeters.x,
          yM: ptMeters.y,
          label: `QR Anchor (${activeFloor.levelCode})`,
        });
        setSelectedAnchorId(anch.id);
        setSelectedNodeId(null);
        setSelectedWallId(null);
        setBannerMsg(`Placed QR anchor ${anch.code} at (${anch.xM}m, ${anch.yM}m).`);
        await onRefreshBundle();
      } catch (err) {
        setBannerMsg(err instanceof Error ? err.message : 'Failed placing anchor');
      }
    }
  };

  const handleSelectNode = async (node: NavNode) => {
    if (activeTool === 'graph' && pendingConnectFromId && pendingConnectFromId !== node.id) {
      try {
        await ipsApi.createEdge(bundle.building.id, {fromNodeId: pendingConnectFromId, toNodeId: node.id});
        setPendingConnectFromId(null);
        setBannerMsg(`Connected edge to ${node.code}.`);
        await onRefreshBundle();
      } catch (err) {
        setBannerMsg(err instanceof Error ? err.message : 'Failed creating edge');
      }
      return;
    }
    setSelectedNodeId(node.id);
    setSelectedAnchorId(null);
    setSelectedWallId(null);
  };

  const handleSaveChanges = async () => {
    if (!activeFloor) return;
    const x1 = Number.parseFloat(p1Wx);
    const y1 = Number.parseFloat(p1Wy);
    const x2 = Number.parseFloat(p2Wx);
    const y2 = Number.parseFloat(p2Wy);
    if (![x1, y1, x2, y2].every(Number.isFinite)) {
      setBannerMsg('Helmert world coordinates must be valid finite numbers.');
      return;
    }
    if (selectedNode) {
      const parsedCost = Number.parseFloat(nodeCost);
      if (!nodeCode.trim() || !nodeLabel.trim() || !Number.isFinite(parsedCost) || parsedCost <= 0) {
        setBannerMsg('Node code, label, and positive base cost are required.');
        return;
      }
    }

    setSaving(true);
    try {
      const hRes = await ipsApi.updateHelmert(bundle.building.id, activeFloor.id, {
        refP1PxX: p1Px.x,
        refP1PxY: p1Px.y,
        refP1WorldX: x1,
        refP1WorldY: y1,
        refP2PxX: p2Px.x,
        refP2PxY: p2Px.y,
        refP2WorldX: x2,
        refP2WorldY: y2,
      });
      if (selectedNode) {
        await ipsApi.updateNode(selectedNode.id, {
          code: nodeCode.trim(),
          label: nodeLabel.trim(),
          nodeType: selectedNode.nodeType,
          xM: selectedNode.xM,
          yM: selectedNode.yM,
          baseCost: Number.parseFloat(nodeCost),
        });
      }
      setBannerMsg(
        `Saved Helmert calibration (${hRes.helmertScale.toFixed(4)} m/px, ${hRes.helmertRotationDeg.toFixed(2)}°)${
          selectedNode ? ` & node ${nodeCode.trim()}` : ''
        }.`,
      );
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Save failed');
    } finally {
      setSaving(false);
    }
  };

  const handleDeleteSelected = async () => {
    try {
      if (selectedNode) {
        await ipsApi.deleteNode(selectedNode.id);
        setSelectedNodeId(null);
        setBannerMsg(`Deleted node ${selectedNode.code} and incident edges.`);
      } else if (selectedAnchor) {
        await ipsApi.deleteAnchor(selectedAnchor.id);
        setSelectedAnchorId(null);
        setBannerMsg(`Deleted anchor ${selectedAnchor.code}.`);
      } else if (selectedWall) {
        await ipsApi.deleteWall(selectedWall.id);
        setSelectedWallId(null);
        setBannerMsg(`Deleted wall polygon ${selectedWall.label}.`);
      }
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Delete failed');
    }
  };

  const handleValidateGraph = async () => {
    try {
      const report = await ipsApi.validateGraph(bundle.building.id);
      setValidationReport(report);
      setBannerMsg(report.message);
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Validation failed');
    }
  };

  const handleUploadCad = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file || !activeFloor) return;
    try {
      await ipsApi.uploadCad(bundle.building.id, activeFloor.id, file);
      setBannerMsg(`Uploaded ${file.name} to RustFS bucket.`);
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'CAD upload failed');
    } finally {
      e.target.value = '';
    }
  };

  const floorLabel = (code: string) =>
    code === '2F' ? 'Floor 2 (2F)' : code === '1F' ? 'Floor 1 (1F)' : 'Ground Floor (GF)';

  return (
    <div className="flex flex-col h-full">
      <header
        className="h-[60px] shrink-0 px-4 flex items-center justify-between gap-3"
        style={FLUENT_SURFACES.acrylicHeader}
      >
        <div className="flex items-center gap-3 min-w-0">
          <div className="flex items-center gap-1.5 text-[14px] whitespace-nowrap shrink-0">
            <span style={{color: tokens.colorNeutralForeground3}}>Headquarters</span>
            <span style={{color: tokens.colorNeutralForeground4}} aria-hidden="true">›</span>
            <span className="font-semibold" style={{color: tokens.colorNeutralForeground1}}>Map Studio</span>
          </div>

          <Dropdown
            size="medium"
            appearance="filled-lighter"
            value={floorLabel(activeFloorCode)}
            selectedOptions={[activeFloorCode]}
            onOptionSelect={(_, data) => data.optionValue && setActiveFloorCode(data.optionValue)}
            style={{minWidth: 146}}
          >
            {[...bundle.floors].reverse().map((fl) => (
              <Option key={fl.id} value={fl.levelCode}>
                {floorLabel(fl.levelCode)}
              </Option>
            ))}
          </Dropdown>

          <Toolbar
            size="small"
            aria-label="CAD Spatial Editing Tools"
            className="hidden xl:flex"
            style={{
              backgroundColor: tokens.colorNeutralBackground3,
              border: `1px solid ${tokens.colorNeutralStroke2}`,
              borderRadius: '12px',
              padding: '3px',
              gap: '3px',
            }}
          >
            {[
              {id: 'helmert' as const, label: '2-Point Helmert', icon: <AnchorIcon className="w-4 h-4" />},
              {id: 'wall' as const, label: 'Wall Polygon', icon: <ShapeIntersect24Regular style={{width: 16, height: 16}} />},
              {id: 'graph' as const, label: 'Nav Graph', icon: <Share24Regular style={{width: 16, height: 16}} />},
              {id: 'anchor' as const, label: 'QR / Wi-Fi Anchor', icon: <QrCode24Regular style={{width: 16, height: 16}} />},
            ].map((tool) => {
              const active = activeTool === tool.id;
              return (
                <ToggleButton
                  key={tool.id}
                  size="small"
                  appearance="subtle"
                  checked={active}
                  icon={tool.icon}
                  onClick={() => {
                    setActiveTool(tool.id);
                    setPendingWallPts([]);
                  }}
                  style={
                    active
                      ? {
                          backgroundColor: '#FFFFFF',
                          color: IPS_TOKENS.brandPrimary,
                          fontWeight: 600,
                          borderRadius: '9px',
                          boxShadow: tokens.shadow2,
                        }
                      : {borderRadius: '9px'}
                  }
                >
                  {tool.label}
                </ToggleButton>
              );
            })}
          </Toolbar>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <input ref={cadInputRef} type="file" accept=".svg,.png,.jpg,.jpeg,.dxf" className="hidden" onChange={handleUploadCad} />
          <Tooltip content="Upload CAD SVG/PNG to RustFS Bucket" relationship="label">
            <Button size="medium" appearance="subtle" icon={<ArrowUpload24Regular />} onClick={() => cadInputRef.current?.click()}>
              CAD
            </Button>
          </Tooltip>
          <Button size="medium" appearance={view3D ? 'primary' : 'outline'} icon={<Cube24Regular />} onClick={() => setView3D((v) => !v)}>
            {view3D ? '2D View' : '3D Extrude'}
          </Button>
          <Button
            size="medium"
            appearance="primary"
            shape="rounded"
            icon={<CheckmarkCircle24Regular />}
            onClick={handleValidateGraph}
            style={{boxShadow: '0 3px 10px rgba(107, 45, 158, 0.24)'}}
          >
            Validate Graph
          </Button>
        </div>
      </header>

      <div className="flex-1 min-h-0 p-3.5 flex gap-3.5">
        <div className="relative flex-1 min-w-0 flex flex-col gap-2.5">
          {bannerMsg && (
            <MessageBar intent={validationReport && !validationReport.valid ? 'error' : 'info'} shape="rounded">
              <MessageBarBody>{bannerMsg}</MessageBarBody>
              <MessageBarActions
                containerAction={
                  <Button
                    appearance="transparent"
                    size="small"
                    icon={<Dismiss24Regular />}
                    aria-label="Dismiss message"
                    onClick={() => setBannerMsg('')}
                  />
                }
              />
            </MessageBar>
          )}

          <div
            className="relative flex-1 min-h-0 rounded-2xl overflow-hidden"
            style={{boxShadow: tokens.shadow4, border: `1px solid ${tokens.colorNeutralStroke2}`}}
          >
            {view3D ? (
              <Floor3DExtruder
                floors={bundle.floors}
                walls={bundle.walls}
                nodes={bundle.nodes}
                edges={bundle.edges}
                anchors={bundle.anchors}
                activeFloorCode={activeFloorCode}
                onSelectFloorCode={setActiveFloorCode}
              />
            ) : (
              <>
                <FloorMapCanvas
                  mode="studio"
                  building={bundle.building}
                  floor={activeFloor}
                  walls={bundle.walls}
                  nodes={bundle.nodes}
                  edges={bundle.edges}
                  anchors={bundle.anchors}
                  selectedNodeId={selectedNodeId}
                  selectedAnchorId={selectedAnchorId}
                  selectedWallId={selectedWallId}
                  activeTool={activeTool}
                  pendingWallPoints={pendingWallPts}
                  pendingConnectFromId={pendingConnectFromId}
                  helmertPoints={{p1: p1Px, p2: p2Px}}
                  layers={layers}
                  onSelectNode={handleSelectNode}
                  onSelectAnchor={(a) => {
                    setSelectedAnchorId(a.id);
                    setSelectedNodeId(null);
                    setSelectedWallId(null);
                  }}
                  onSelectWall={(w) => {
                    setSelectedWallId(w.id);
                    setSelectedNodeId(null);
                    setSelectedAnchorId(null);
                  }}
                  onCanvasClickMeters={handleCanvasClickMeters}
                />

                <Toolbar
                  size="small"
                  aria-label="Map Layers"
                  className="absolute bottom-4 left-1/2 -translate-x-1/2 z-20"
                  style={{
                    ...FLUENT_SURFACES.floatingCapsule,
                    padding: '4px',
                    gap: '3px',
                  }}
                >
                  {[
                    {key: 'walls' as const, label: 'Walls', icon: <Layer24Regular style={{width: 15, height: 15}} />},
                    {key: 'graph' as const, label: 'Graph', icon: <Share24Regular style={{width: 15, height: 15}} />},
                    {key: 'anchors' as const, label: 'Anchors', icon: <Pin24Regular style={{width: 15, height: 15}} />},
                    {key: 'map' as const, label: 'Map', icon: <Map24Regular style={{width: 15, height: 15}} />},
                  ].map((l) => {
                    const on = layers[l.key];
                    return (
                      <ToggleButton
                        key={l.key}
                        size="small"
                        appearance="subtle"
                        checked={on}
                        icon={l.icon}
                        onClick={() => setLayers((prev) => ({...prev, [l.key]: !prev[l.key]}))}
                        style={
                          on
                            ? {
                                backgroundColor: IPS_TOKENS.lavenderSoft,
                                color: IPS_TOKENS.brandPrimary,
                                fontWeight: 600,
                                borderRadius: '10px',
                              }
                            : {borderRadius: '10px'}
                        }
                      >
                        {l.label}
                      </ToggleButton>
                    );
                  })}
                </Toolbar>
              </>
            )}
          </div>
        </div>

        <aside
          className="w-[344px] shrink-0 flex flex-col overflow-hidden"
          style={FLUENT_SURFACES.elevatedCard}
        >
          <div
            className="px-4 py-3 flex items-center gap-2 shrink-0"
            style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}
          >
            <div
              className="w-7 h-7 rounded-lg flex items-center justify-center shrink-0"
              style={{backgroundColor: IPS_TOKENS.lavenderSoft, color: IPS_TOKENS.brandPrimary}}
            >
              <Info24Regular style={{width: 16, height: 16}} />
            </div>
            <h2 className="text-[14px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
              Inspector &amp; Properties
            </h2>
          </div>

          <div className="flex-1 overflow-y-auto px-4 py-3.5 flex flex-col gap-3.5">
            <section className="flex flex-col gap-2">
              <div className="flex items-center gap-1.5 text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                <AnchorIcon className="w-4 h-4 text-[#6B2D9E]" />
                <span>2-Point Helmert Georeference</span>
              </div>

              <div className="grid grid-cols-2 gap-y-1 text-xs">
                <span style={{color: tokens.colorNeutralForeground3}}>Scale:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  {(helmertPreview?.scale ?? activeFloor.helmertScale).toFixed(4)} m/px
                </span>
                <span style={{color: tokens.colorNeutralForeground3}}>Rotation:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  {(helmertPreview?.rotationDeg ?? activeFloor.helmertRotationDeg).toFixed(2)}° N
                </span>
                <span style={{color: tokens.colorNeutralForeground3}}>Accuracy:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  ±{(helmertPreview?.accuracyM ?? activeFloor.helmertAccuracyM).toFixed(2)} m
                </span>
              </div>

              <div className="flex flex-col gap-1">
                <Label size="small" style={{color: tokens.colorNeutralForeground3, fontSize: 11}}>
                  Reference Point 1
                </Label>
                <div className="grid grid-cols-2 gap-2">
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="text-[11px] font-medium shrink-0" style={{color: tokens.colorNeutralForeground3}}>X:</span>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={p1Wx}
                      onChange={(_, d) => setP1Wx(d.value)}
                      contentAfter={<span className="text-[10px]" style={{color: tokens.colorNeutralForeground4}}>m</span>}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="text-[11px] font-medium shrink-0" style={{color: tokens.colorNeutralForeground3}}>Y:</span>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={p1Wy}
                      onChange={(_, d) => setP1Wy(d.value)}
                      contentAfter={<span className="text-[10px]" style={{color: tokens.colorNeutralForeground4}}>m</span>}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                </div>
              </div>

              <div className="flex flex-col gap-1">
                <Label size="small" style={{color: tokens.colorNeutralForeground3, fontSize: 11}}>
                  Reference Point 2
                </Label>
                <div className="grid grid-cols-2 gap-2">
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="text-[11px] font-medium shrink-0" style={{color: tokens.colorNeutralForeground3}}>X:</span>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={p2Wx}
                      onChange={(_, d) => setP2Wx(d.value)}
                      contentAfter={<span className="text-[10px]" style={{color: tokens.colorNeutralForeground4}}>m</span>}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="text-[11px] font-medium shrink-0" style={{color: tokens.colorNeutralForeground3}}>Y:</span>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={p2Wy}
                      onChange={(_, d) => setP2Wy(d.value)}
                      contentAfter={<span className="text-[10px]" style={{color: tokens.colorNeutralForeground4}}>m</span>}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                </div>
              </div>
            </section>

            <Divider />

            <section className="flex flex-col gap-2">
              {selectedNode ? (
                <>
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-2 text-[13px] font-semibold min-w-0" style={{color: tokens.colorNeutralForeground1}}>
                      <span className="w-2.5 h-2.5 rounded-full shrink-0" style={{backgroundColor: IPS_TOKENS.brandPrimary}} />
                      <span className="truncate">Selected Node: {selectedNode.code}</span>
                    </div>
                    <Button
                      size="small"
                      appearance="subtle"
                      onClick={() => setPendingConnectFromId((prev) => (prev === selectedNode.id ? null : selectedNode.id))}
                      style={{color: IPS_TOKENS.brandPrimary, minWidth: 'auto', paddingInline: 6, fontSize: 11, fontWeight: 600}}
                    >
                      {pendingConnectFromId === selectedNode.id ? 'Click target...' : '+ Link Edge'}
                    </Button>
                  </div>

                  <div className="grid grid-cols-2 gap-y-1 text-xs items-center">
                    <span style={{color: tokens.colorNeutralForeground3}}>Type:</span>
                    <span className="text-right font-semibold" style={{color: tokens.colorNeutralForeground1}}>{selectedNode.label}</span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Coordinates:</span>
                    <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                      ({selectedNode.xM.toFixed(2)}, {selectedNode.yM.toFixed(2)}) m
                    </span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Floor Level:</span>
                    <span className="text-right font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                      {activeFloor.levelCode === '2F' ? 'Level 2 (2F)' : activeFloor.levelCode === '1F' ? 'Level 1 (1F)' : 'Ground Floor (GF)'}
                    </span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Edges:</span>
                    <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                      {selectedNodeEdgeCount} connected
                    </span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Base Cost:</span>
                    <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                      {selectedNode.baseCost.toFixed(1)} m/s
                    </span>
                  </div>

                  <div className="flex flex-col gap-2 pt-1">
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Node Label</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={nodeLabel}
                        onChange={(_, d) => setNodeLabel(d.value)}
                        placeholder="Corridor Waypoint"
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                    <div className="grid grid-cols-2 gap-2">
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Node Code</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={nodeCode}
                          onChange={(_, d) => setNodeCode(d.value)}
                          placeholder="Code"
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Cost (m/s)</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={nodeCost}
                          onChange={(_, d) => setNodeCost(d.value)}
                          placeholder="Cost"
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                    </div>
                  </div>
                </>
              ) : selectedAnchor ? (
                <div>
                  <div className="text-[13px] font-semibold mb-1.5" style={{color: tokens.colorNeutralForeground1}}>
                    Selected Anchor: {selectedAnchor.code}
                  </div>
                  <div className="grid grid-cols-2 gap-y-1 text-xs">
                    <span style={{color: tokens.colorNeutralForeground3}}>Kind:</span>
                    <span className="text-right font-semibold uppercase">{selectedAnchor.anchorType}</span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Label:</span>
                    <span className="text-right font-semibold">{selectedAnchor.label}</span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Coordinates:</span>
                    <span className="text-right font-semibold tabular-nums">
                      ({selectedAnchor.xM.toFixed(2)}, {selectedAnchor.yM.toFixed(2)}) m
                    </span>
                  </div>
                </div>
              ) : selectedWall ? (
                <div>
                  <div className="text-[13px] font-semibold mb-1.5" style={{color: IPS_TOKENS.wallRedStroke}}>
                    Selected Wall: {selectedWall.label}
                  </div>
                  <div className="grid grid-cols-2 gap-y-1 text-xs">
                    <span style={{color: tokens.colorNeutralForeground3}}>Vertices:</span>
                    <span className="text-right font-semibold tabular-nums">{selectedWall.points.length}</span>
                    <span style={{color: tokens.colorNeutralForeground3}}>Buffer:</span>
                    <span className="text-right font-semibold tabular-nums">{selectedWall.bufferM} m</span>
                  </div>
                </div>
              ) : (
                <div className="text-xs" style={{color: tokens.colorNeutralForeground3}}>
                  Click any navigation node, anchor, or wall polygon on the canvas to inspect.
                </div>
              )}
            </section>

            <Divider />

            <section className="flex flex-col gap-1.5">
              <div className="flex items-center gap-1.5 text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                <span className="w-3 h-3 rounded-xs bg-[#FDF3F4] border border-[#D13438] inline-block" />
                <span>Wall Collision Constraint</span>
              </div>
              <div className="grid grid-cols-2 gap-y-1 text-xs">
                <span style={{color: tokens.colorNeutralForeground3}}>Mode:</span>
                <span className="text-right font-semibold" style={{color: tokens.colorNeutralForeground1}}>Strict Avoidance</span>
                <span style={{color: tokens.colorNeutralForeground3}}>Filter Buffer:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>0.4 m</span>
                <span style={{color: tokens.colorNeutralForeground3}}>Collision Polygons:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  {floorWallCount} active
                </span>
              </div>
            </section>
          </div>

          <div
            className="p-3.5 grid grid-cols-2 gap-2 shrink-0"
            style={{
              backgroundColor: tokens.colorNeutralBackground2,
              borderTop: `1px solid ${tokens.colorNeutralStroke2}`,
            }}
          >
            <Button appearance="outline" shape="rounded" onClick={handleDeleteSelected} disabled={!selectedNode && !selectedAnchor && !selectedWall}>
              {selectedAnchor ? 'Delete Anchor' : selectedWall ? 'Delete Wall' : 'Delete Node'}
            </Button>
            <Button appearance="primary" shape="rounded" onClick={handleSaveChanges} disabled={saving}>
              {saving ? 'Saving...' : 'Save Changes'}
            </Button>
          </div>
        </aside>
      </div>
    </div>
  );
}
