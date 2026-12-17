import {useEffect, useMemo, useRef, useState, type FormEvent, type MouseEvent} from 'react';
import {
  Button,
  Checkbox,
  Dialog,
  DialogBody,
  DialogContent,
  DialogSurface,
  DialogTitle,
  Divider,
  Dropdown,
  Input,
  Label,
  MessageBar,
  MessageBarActions,
  MessageBarBody,
  Option,
  Switch,
  ToggleButton,
  Toolbar,
  Tooltip,
  tokens,
} from '@fluentui/react-components';
import {
  Add24Regular,
  ArrowUpload24Regular,
  Building24Regular,
  CheckmarkCircle24Regular,
  Cube24Regular,
  Delete24Regular,
  Dismiss24Regular,
  Edit24Regular,
  Info24Regular,
  Layer24Regular,
  Map24Regular,
  Pin24Regular,
  QrCode24Regular,
  Share24Regular,
  ShapeIntersect24Regular,
  Wand24Regular,
  Wifi124Regular,
} from '@fluentui/react-icons';
import {Anchor as AnchorIcon} from 'lucide-react';
import {ipsApi} from '../api/client';
import {Floor3DExtruder} from '../components/Floor3DExtruder';
import {FloorMapCanvas, type StudioTool} from '../components/FloorMapCanvas';
import {FLUENT_SURFACES, IPS_TOKENS} from '../theme/fluentPurpleTheme';
import type {
  Anchor,
  Building,
  BuildingBundle,
  Floor,
  GraphValidationReport,
  NavEdge,
  NavNode,
  Point2D,
  WallPolygon,
} from '../types/ips';
import {getFloorCadSize} from '../utils/helmert';

interface MapStudioPageProps {
  bundle: BuildingBundle;
  buildings: Building[];
  canEdit?: boolean;
  onSelectBuilding: (buildingId: string) => Promise<void>;
  onRefreshBundle: (buildingIdOverride?: string) => Promise<void>;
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

const BSSID_PATTERN = /^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$/;
const NODE_TYPES: Array<NavNode['nodeType']> = ['corridor', 'room', 'stairs', 'elevator', 'entrance'];
const EDGE_TYPES: Array<NavEdge['edgeType']> = ['walkway', 'stairs', 'elevator'];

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

function estimatePressureFromElevation(elevM: number): number {
  const p = 1013.25 * Math.pow(1.0 - 2.25577e-5 * elevM, 5.25588);
  return Math.round(p * 100) / 100;
}

export function MapStudioPage({bundle, buildings, canEdit = true, onSelectBuilding, onRefreshBundle}: MapStudioPageProps) {
  const sortedFloors = useMemo(
    () => [...bundle.floors].sort((a, b) => b.elevationM - a.elevationM),
    [bundle.floors],
  );

  const [activeFloorCode, setActiveFloorCode] = useState<string>(sortedFloors[0]?.levelCode || '2F');
  const [view3D, setView3D] = useState(false);
  const [activeTool, setActiveTool] = useState<StudioTool>(canEdit ? 'graph' : 'select');
  const [newAnchorType, setNewAnchorType] = useState<'qr' | 'wifi'>('qr');
  const [pendingEdgeType, setPendingEdgeType] = useState<'auto' | NavEdge['edgeType']>('auto');
  const [layers, setLayers] = useState({walls: true, graph: true, anchors: true, map: true});

  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedAnchorId, setSelectedAnchorId] = useState<string | null>(null);
  const [selectedWallId, setSelectedWallId] = useState<string | null>(null);
  const [pendingWallPts, setPendingWallPts] = useState<Point2D[]>([]);
  const [pendingConnectFromId, setPendingConnectFromId] = useState<string | null>(null);

  const [validationReport, setValidationReport] = useState<GraphValidationReport | null>(null);
  const [bannerMsg, setBannerMsg] = useState<string>('');
  const [saving, setSaving] = useState(false);
  const [extractingWalls, setExtractingWalls] = useState(false);
  const cadInputRef = useRef<HTMLInputElement | null>(null);

  // Building & Floor CRUD modal states
  const [buildingModal, setBuildingModal] = useState<{mode: 'create' | 'edit'} | null>(null);
  const [bName, setBName] = useState('');
  const [bCode, setBCode] = useState('');
  const [bLat, setBLat] = useState('-6.2088');
  const [bLng, setBLng] = useState('106.8456');
  const [bRot, setBRot] = useState('0');

  const [floorModal, setFloorModal] = useState<{mode: 'create' | 'edit'; floor?: Floor} | null>(null);
  const [fLevelCode, setFLevelCode] = useState('');
  const [fName, setFName] = useState('');
  const [fElev, setFElev] = useState('0');
  const [fHeight, setFHeight] = useState('3.6');
  const [fPressure, setFPressure] = useState('1013.25');
  const [fPressureTouched, setFPressureTouched] = useState(false);

  // Clear cross-building state when switching buildings
  useEffect(() => {
    setValidationReport(null);
    setPendingConnectFromId(null);
    setPendingWallPts([]);
    setSelectedAnchorId(null);
    setSelectedWallId(null);
    setBannerMsg('');
    if (!canEdit) setActiveTool('select');
  }, [bundle.building.id, canEdit]);

  // Keep activeFloorCode valid when building changes or floors change
  useEffect(() => {
    if (!sortedFloors.some((f) => f.levelCode === activeFloorCode)) {
      setActiveFloorCode(sortedFloors[0]?.levelCode || '');
    }
  }, [sortedFloors, activeFloorCode]);

  const activeFloor = useMemo(
    () => sortedFloors.find((f) => f.levelCode === activeFloorCode) || sortedFloors[0],
    [sortedFloors, activeFloorCode],
  );

  const floorById = useMemo(() => new Map(bundle.floors.map((f) => [f.id, f])), [bundle.floors]);
  const nodeById = useMemo(() => new Map(bundle.nodes.map((n) => [n.id, n])), [bundle.nodes]);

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

  const prevFloorIdRef = useRef<string | null>(null);

  useEffect(() => {
    if (!activeFloor) return;
    setP1Wx(activeFloor.refP1WorldX.toFixed(2));
    setP1Wy(activeFloor.refP1WorldY.toFixed(2));
    setP2Wx(activeFloor.refP2WorldX.toFixed(2));
    setP2Wy(activeFloor.refP2WorldY.toFixed(2));
    setP1Px({x: activeFloor.refP1PxX, y: activeFloor.refP1PxY});
    setP2Px({x: activeFloor.refP2PxX, y: activeFloor.refP2PxY});

    if (prevFloorIdRef.current !== activeFloor.id) {
      prevFloorIdRef.current = activeFloor.id;
      setPendingWallPts([]);
      const floorNodes = bundle.nodes.filter((n) => n.floorId === activeFloor.id);
      const preferred = floorNodes.find((n) => n.code === 'N-248') || floorNodes[0];
      setSelectedNodeId(preferred?.id ?? null);
      setSelectedAnchorId(null);
      setSelectedWallId(null);
    }
  }, [activeFloor?.id, activeFloor?.updatedAt]);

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

  // Selected Node editable fields
  const [nodeCode, setNodeCode] = useState('');
  const [nodeLabel, setNodeLabel] = useState('');
  const [nodeType, setNodeType] = useState<NavNode['nodeType']>('corridor');
  const [nodeConnectorGroup, setNodeConnectorGroup] = useState('');
  const [nodeCost, setNodeCost] = useState('1.0');
  const [nodeX, setNodeX] = useState('0');
  const [nodeY, setNodeY] = useState('0');

  useEffect(() => {
    if (selectedNode) {
      setNodeCode(selectedNode.code);
      setNodeLabel(selectedNode.label);
      setNodeType(selectedNode.nodeType);
      setNodeConnectorGroup(selectedNode.connectorGroup || '');
      setNodeCost(selectedNode.baseCost.toFixed(1));
      setNodeX(selectedNode.xM.toFixed(2));
      setNodeY(selectedNode.yM.toFixed(2));
    }
  }, [selectedNode?.id, selectedNode?.updatedAt]);

  // Selected Wall editable fields
  const [wallLabel, setWallLabel] = useState('');
  const [wallBuffer, setWallBuffer] = useState('0.40');
  const [wallStrict, setWallStrict] = useState(true);

  useEffect(() => {
    if (selectedWall) {
      setWallLabel(selectedWall.label);
      setWallBuffer(selectedWall.bufferM.toFixed(2));
      setWallStrict(selectedWall.strictAvoidance);
    }
  }, [selectedWall?.id, selectedWall?.updatedAt]);

  // Selected Anchor editable fields
  const [anchCode, setAnchCode] = useState('');
  const [anchLabel, setAnchLabel] = useState('');
  const [anchType, setAnchType] = useState<'qr' | 'wifi'>('qr');
  const [anchBssid, setAnchBssid] = useState('');
  const [anchTxPower, setAnchTxPower] = useState('-42');
  const [anchX, setAnchX] = useState('0');
  const [anchY, setAnchY] = useState('0');
  const [anchHeading, setAnchHeading] = useState('0');

  useEffect(() => {
    if (selectedAnchor) {
      setAnchCode(selectedAnchor.code);
      setAnchLabel(selectedAnchor.label);
      setAnchType(selectedAnchor.anchorType);
      setAnchBssid(selectedAnchor.bssid || '');
      setAnchTxPower(String(selectedAnchor.txPowerDbm ?? -42));
      setAnchX(selectedAnchor.xM.toFixed(2));
      setAnchY(selectedAnchor.yM.toFixed(2));
      setAnchHeading(selectedAnchor.headingDeg.toFixed(1));
    }
  }, [selectedAnchor?.id, selectedAnchor?.updatedAt]);

  const selectedNodeEdges = useMemo(() => {
    if (!selectedNode) return [] as NavEdge[];
    return bundle.edges.filter((e) => e.fromNodeId === selectedNode.id || e.toNodeId === selectedNode.id);
  }, [bundle.edges, selectedNode]);

  const floorWallCount = useMemo(
    () => bundle.walls.filter((w) => w.floorId === activeFloor?.id).length,
    [bundle.walls, activeFloor?.id],
  );

  const pendingConnectFromNode = useMemo(
    () => (pendingConnectFromId ? nodeById.get(pendingConnectFromId) : undefined),
    [pendingConnectFromId, nodeById],
  );

  const finishWallPolygon = async (pointsToSave?: Point2D[]) => {
    if (!activeFloor) return;
    const pts = pointsToSave || pendingWallPts;
    if (pts.length < 3) {
      setBannerMsg('A wall polygon needs at least 3 vertices.');
      return;
    }
    try {
      const created = await ipsApi.createWall(activeFloor.id, {
        label: `Wall-${floorWallCount + 1}`,
        points: pts,
        bufferM: 0.4,
        strictAvoidance: true,
      });
      setPendingWallPts([]);
      setSelectedWallId(created.id);
      setSelectedNodeId(null);
      setSelectedAnchorId(null);
      setBannerMsg(`Created collision wall polygon ${created.label} (${pts.length} vertices).`);
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Failed creating wall');
    }
  };

  const handleCanvasClickMeters = async (ptMeters: Point2D, ptPx: Point2D) => {
    if (!activeFloor) return;
    if (!canEdit) {
      setBannerMsg('Read-only access: Operator or Admin role is required to modify CAD geometry, graphs, or anchors.');
      return;
    }
    if (activeTool === 'helmert') {
      if (helmertPickIdx === 1) {
        setP1Px(ptPx);
        setHelmertPickIdx(2);
        setBannerMsg(`Reference Point 1 pinned at (${ptPx.x}, ${ptPx.y}) px. Click canvas to place P2.`);
      } else {
        setP2Px(ptPx);
        setHelmertPickIdx(1);
        setBannerMsg(`Reference Point 2 pinned at (${ptPx.x}, ${ptPx.y}) px. Click Save Changes.`);
      }
      return;
    }

    if (activeTool === 'wall') {
      const next = [...pendingWallPts, ptMeters];
      setPendingWallPts(next);
      setBannerMsg(
        next.length < 3
          ? `Wall Polygon: ${next.length} vertex placed (place at least 3, then double-click or click P0/Finish).`
          : `Wall Polygon: ${next.length} vertices placed. Click P0, double-click, or press Finish Wall.`,
      );
      return;
    }

    if (activeTool === 'graph') {
      try {
        const sameFloorPrev =
          selectedNodeId && nodeById.get(selectedNodeId)?.floorId === activeFloor.id ? selectedNodeId : undefined;
        const res = await ipsApi.createNode(activeFloor.id, {
          xM: ptMeters.x,
          yM: ptMeters.y,
          nodeType: 'corridor',
          label: 'Corridor Waypoint',
          connectToNodeId: sameFloorPrev,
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
        const floorAnchCount = bundle.anchors.filter((a) => a.floorId === activeFloor.id).length;
        const macSuffix = String(10 + (floorAnchCount % 89)).padStart(2, '0');
        const anch = await ipsApi.createAnchor(activeFloor.id, {
          anchorType: newAnchorType,
          xM: ptMeters.x,
          yM: ptMeters.y,
          label: newAnchorType === 'qr' ? `QR Anchor (${activeFloor.levelCode})` : `Wi-Fi AP (${activeFloor.levelCode})`,
          bssid: newAnchorType === 'wifi' ? `AA:BB:CC:00:01:${macSuffix}` : '',
          txPowerDbm: newAnchorType === 'wifi' ? -42 : 0,
        });
        setSelectedAnchorId(anch.id);
        setSelectedNodeId(null);
        setSelectedWallId(null);
        setBannerMsg(
          `Placed ${newAnchorType.toUpperCase()} anchor ${anch.code} at (${anch.xM}m, ${anch.yM}m). Edit details in Inspector.`,
        );
        await onRefreshBundle();
      } catch (err) {
        setBannerMsg(err instanceof Error ? err.message : 'Failed placing anchor');
      }
    }
  };

  const handleSelectNode = async (node: NavNode) => {
    if (canEdit && activeTool === 'graph' && pendingConnectFromId && pendingConnectFromId !== node.id) {
      try {
        const fromNode = nodeById.get(pendingConnectFromId);
        const crossFloor = fromNode && fromNode.floorId !== node.floorId;
        const resolvedEdgeType: NavEdge['edgeType'] =
          pendingEdgeType !== 'auto'
            ? pendingEdgeType
            : crossFloor
              ? fromNode?.nodeType === 'elevator' || node.nodeType === 'elevator'
                ? 'elevator'
                : 'stairs'
              : 'walkway';
        const costWeight = resolvedEdgeType === 'walkway' ? 1.0 : resolvedEdgeType === 'stairs' ? 1.4 : 1.1;
        await ipsApi.createEdge(bundle.building.id, {
          fromNodeId: pendingConnectFromId,
          toNodeId: node.id,
          edgeType: resolvedEdgeType,
          costWeight,
          bidirectional: true,
        });
        setPendingConnectFromId(null);
        setBannerMsg(
          `Connected ${fromNode?.code || 'node'} → ${node.code} via ${resolvedEdgeType}${crossFloor ? ' (cross-floor)' : ''}.`,
        );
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

  const handleUpdateEdge = async (edge: NavEdge, patch: Partial<Pick<NavEdge, 'edgeType' | 'costWeight' | 'bidirectional'>>) => {
    try {
      await ipsApi.updateEdge(edge.id, {
        edgeType: patch.edgeType ?? edge.edgeType,
        costWeight: patch.costWeight ?? edge.costWeight,
        bidirectional: patch.bidirectional ?? edge.bidirectional,
      });
      await onRefreshBundle();
      setBannerMsg(`Updated edge (${patch.edgeType ?? edge.edgeType}).`);
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Failed updating edge');
    }
  };

  const handleDeleteEdge = async (edgeId: string) => {
    try {
      await ipsApi.deleteEdge(edgeId);
      await onRefreshBundle();
      setBannerMsg('Removed navigation edge.');
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Failed deleting edge');
    }
  };

  const handleSaveChanges = async () => {
    if (!activeFloor) return;
    const x1 = Number.parseFloat(p1Wx);
    const y1 = Number.parseFloat(p1Wy);
    const x2 = Number.parseFloat(p2Wx);
    const y2 = Number.parseFloat(p2Wy);

    const helmertChanged =
      activeTool === 'helmert' ||
      Math.abs(p1Px.x - activeFloor.refP1PxX) > 0.5 ||
      Math.abs(p1Px.y - activeFloor.refP1PxY) > 0.5 ||
      Math.abs(p2Px.x - activeFloor.refP2PxX) > 0.5 ||
      Math.abs(p2Px.y - activeFloor.refP2PxY) > 0.5 ||
      !Number.isFinite(x1) ||
      !Number.isFinite(y1) ||
      !Number.isFinite(x2) ||
      !Number.isFinite(y2) ||
      Math.abs(x1 - activeFloor.refP1WorldX) > 0.01 ||
      Math.abs(y1 - activeFloor.refP1WorldY) > 0.01 ||
      Math.abs(x2 - activeFloor.refP2WorldX) > 0.01 ||
      Math.abs(y2 - activeFloor.refP2WorldY) > 0.01;

    if (helmertChanged && ![x1, y1, x2, y2].every(Number.isFinite)) {
      setBannerMsg('Helmert world coordinates must be valid finite numbers.');
      return;
    }
    if (!helmertChanged && !selectedNode && !selectedWall && !selectedAnchor) {
      setBannerMsg('Select a node, wall, or anchor, or adjust Helmert reference points before saving.');
      return;
    }

    if (selectedNode) {
      const parsedCost = Number.parseFloat(nodeCost);
      const parsedX = Number.parseFloat(nodeX);
      const parsedY = Number.parseFloat(nodeY);
      if (
        !nodeCode.trim() ||
        !nodeLabel.trim() ||
        !Number.isFinite(parsedCost) ||
        parsedCost <= 0 ||
        !Number.isFinite(parsedX) ||
        !Number.isFinite(parsedY)
      ) {
        setBannerMsg('Node code, label, coordinates, and positive base cost are required.');
        return;
      }
    }

    if (selectedWall) {
      const parsedBuf = Number.parseFloat(wallBuffer);
      if (!wallLabel.trim() || !Number.isFinite(parsedBuf) || parsedBuf <= 0) {
        setBannerMsg('Wall label and positive collision buffer are required.');
        return;
      }
    }

    if (selectedAnchor) {
      const parsedX = Number.parseFloat(anchX);
      const parsedY = Number.parseFloat(anchY);
      const parsedH = Number.parseFloat(anchHeading);
      const parsedTx = Number.parseInt(anchTxPower, 10);
      if (!anchCode.trim() || !anchLabel.trim() || !Number.isFinite(parsedX) || !Number.isFinite(parsedY) || !Number.isFinite(parsedH)) {
        setBannerMsg('Anchor code, label, coordinates, and heading must be valid.');
        return;
      }
      if (anchType === 'wifi') {
        if (!BSSID_PATTERN.test(anchBssid.trim())) {
          setBannerMsg('Valid AP BSSID MAC (XX:XX:XX:XX:XX:XX) is required for Wi-Fi anchors.');
          return;
        }
        if (!Number.isFinite(parsedTx) || parsedTx > 0 || parsedTx < -100) {
          setBannerMsg('Wi-Fi Tx Power at 1m must be between -100 and 0 dBm.');
          return;
        }
      }
    }

    setSaving(true);
    try {
      let helmertSummary = '';
      if (helmertChanged) {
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
        helmertSummary = `Helmert calibration (${hRes.helmertScale.toFixed(4)} m/px, ${hRes.helmertRotationDeg.toFixed(2)}°)`;
      }

      let detailNote = '';
      if (selectedNode) {
        await ipsApi.updateNode(selectedNode.id, {
          code: nodeCode.trim(),
          label: nodeLabel.trim(),
          nodeType,
          xM: Number.parseFloat(nodeX),
          yM: Number.parseFloat(nodeY),
          baseCost: Number.parseFloat(nodeCost),
          connectorGroup: nodeConnectorGroup.trim(),
        });
        detailNote = `node ${nodeCode.trim()}`;
      } else if (selectedWall) {
        await ipsApi.updateWall(selectedWall.id, {
          label: wallLabel.trim(),
          bufferM: Number.parseFloat(wallBuffer),
          strictAvoidance: wallStrict,
        });
        detailNote = `wall ${wallLabel.trim()}`;
      } else if (selectedAnchor) {
        await ipsApi.updateAnchor(selectedAnchor.id, {
          code: anchCode.trim(),
          label: anchLabel.trim(),
          anchorType: anchType,
          bssid: anchType === 'wifi' ? anchBssid.trim().toUpperCase() : '',
          txPowerDbm: anchType === 'wifi' ? Number.parseInt(anchTxPower, 10) : 0,
          xM: Number.parseFloat(anchX),
          yM: Number.parseFloat(anchY),
          headingDeg: Number.parseFloat(anchHeading),
        });
        detailNote = `anchor ${anchCode.trim()}`;
      }

      const parts = [helmertSummary, detailNote].filter(Boolean);
      setBannerMsg(`Saved ${parts.join(' & ')}.`);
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
    if (file.size > 10 * 1024 * 1024) {
      setBannerMsg('CAD file exceeds the 10 MB upload limit.');
      e.target.value = '';
      return;
    }
    try {
      const res = await ipsApi.uploadCad(bundle.building.id, activeFloor.id, file, false);
      setBannerMsg(`Uploaded ${file.name} (${res.cadWidthPx}×${res.cadHeightPx}px) to RustFS.`);
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'CAD upload failed');
    } finally {
      e.target.value = '';
    }
  };

  const handleExtractWalls = async () => {
    if (!activeFloor) return;
    setExtractingWalls(true);
    try {
      const res = await ipsApi.extractFloorWalls(bundle.building.id, activeFloor.id, {
        replaceExisting: true,
        wallThicknessM: 0.35,
      });
      setBannerMsg(`Extracted ${res.createdCount} 3D collision walls from ${activeFloor.levelCode} CAD asset.`);
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Wall extraction failed');
    } finally {
      setExtractingWalls(false);
    }
  };

  const openBuildingModal = (mode: 'create' | 'edit') => {
    if (mode === 'edit') {
      setBName(bundle.building.name);
      setBCode(bundle.building.code);
      setBLat(bundle.building.originLat.toFixed(6));
      setBLng(bundle.building.originLng.toFixed(6));
      setBRot(bundle.building.rotationDeg.toFixed(2));
    } else {
      setBName('');
      setBCode('');
      setBLat('-6.208800');
      setBLng('106.845600');
      setBRot('0');
    }
    setBuildingModal({mode});
  };

  const handleSaveBuilding = async (e: FormEvent) => {
    e.preventDefault();
    const lat = Number.parseFloat(bLat);
    const lng = Number.parseFloat(bLng);
    const rot = Number.parseFloat(bRot);
    if (!bName.trim() || !bCode.trim() || ![lat, lng, rot].every(Number.isFinite)) {
      setBannerMsg('Building name, code, and finite origin coordinates are required.');
      return;
    }
    try {
      if (buildingModal?.mode === 'create') {
        const created = await ipsApi.createBuilding({
          name: bName.trim(),
          code: bCode.trim().toUpperCase(),
          originLat: lat,
          originLng: lng,
          rotationDeg: rot,
        });
        setBuildingModal(null);
        await onSelectBuilding(created.id);
        setBannerMsg(`Created building ${created.code} — ${created.name} with initial GF floor.`);
      } else {
        await ipsApi.updateBuilding(bundle.building.id, {
          name: bName.trim(),
          code: bCode.trim().toUpperCase(),
          originLat: lat,
          originLng: lng,
          rotationDeg: rot,
        });
        setBuildingModal(null);
        await onRefreshBundle();
        setBannerMsg(`Updated building ${bName.trim()}.`);
      }
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Building save failed');
    }
  };

  const openFloorModal = (mode: 'create' | 'edit') => {
    if (mode === 'edit' && activeFloor) {
      setFLevelCode(activeFloor.levelCode);
      setFName(activeFloor.name);
      setFElev(activeFloor.elevationM.toFixed(1));
      setFHeight(activeFloor.heightM.toFixed(1));
      setFPressure(activeFloor.baselinePressureHpa.toFixed(2));
      setFPressureTouched(true);
    } else {
      const nextElev =
        sortedFloors.length > 0 ? sortedFloors[0].elevationM + (sortedFloors[0].heightM || 3.6) : 0;
      const nextIdx = sortedFloors.length;
      setFLevelCode(`${nextIdx}F`);
      setFName(`${bundle.building.name}, Floor ${nextIdx}`);
      setFElev(nextElev.toFixed(1));
      setFHeight('3.6');
      setFPressure(estimatePressureFromElevation(nextElev).toFixed(2));
      setFPressureTouched(false);
    }
    setFloorModal({mode, floor: mode === 'edit' ? activeFloor : undefined});
  };

  const handleSaveFloor = async (e: FormEvent) => {
    e.preventDefault();
    const elev = Number.parseFloat(fElev);
    const h = Number.parseFloat(fHeight);
    const p = Number.parseFloat(fPressure);
    if (!fLevelCode.trim() || !fName.trim() || ![elev, h, p].every(Number.isFinite) || h <= 0) {
      setBannerMsg('Floor code, name, positive ceiling height, and finite elevation/pressure are required.');
      return;
    }
    try {
      if (floorModal?.mode === 'create') {
        const created = await ipsApi.createFloor(bundle.building.id, {
          levelCode: fLevelCode.trim().toUpperCase(),
          name: fName.trim(),
          elevationM: elev,
          heightM: h,
          baselinePressureHpa: p,
        });
        setFloorModal(null);
        await onRefreshBundle();
        setActiveFloorCode(created.levelCode);
        setBannerMsg(`Added floor ${created.levelCode} (${created.elevationM}m).`);
      } else if (floorModal?.floor) {
        const code = fLevelCode.trim().toUpperCase();
        await ipsApi.updateFloor(bundle.building.id, floorModal.floor.id, {
          levelCode: code,
          name: fName.trim(),
          elevationM: elev,
          heightM: h,
          baselinePressureHpa: p,
        });
        setFloorModal(null);
        await onRefreshBundle();
        setActiveFloorCode(code);
        setBannerMsg(`Updated floor ${code}.`);
      }
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Floor save failed');
    }
  };

  const handleDeleteActiveFloor = async () => {
    if (!activeFloor || bundle.floors.length <= 1) {
      setBannerMsg('Cannot delete the only remaining floor in a building.');
      return;
    }
    try {
      await ipsApi.deleteFloor(bundle.building.id, activeFloor.id);
      setSelectedNodeId(null);
      setSelectedAnchorId(null);
      setSelectedWallId(null);
      setPendingWallPts([]);
      setPendingConnectFromId(null);
      setBannerMsg(`Removed floor ${activeFloor.levelCode}.`);
      await onRefreshBundle();
    } catch (err) {
      setBannerMsg(err instanceof Error ? err.message : 'Failed deleting floor');
    }
  };

  const {widthPx: cadW, heightPx: cadH} = activeFloor ? getFloorCadSize(activeFloor) : {widthPx: 760, heightPx: 440};

  return (
    <div className="flex flex-col h-full">
      <header
        className="min-h-[60px] shrink-0 px-4 py-2 flex items-center justify-between gap-2.5 flex-wrap"
        style={FLUENT_SURFACES.acrylicHeader}
      >
        <div className="flex items-center gap-2 min-w-0 flex-wrap">
          {/* Building Selector + CRUD */}
          <div className="flex items-center gap-1">
            <Dropdown
              size="small"
              appearance="filled-lighter"
              value={bundle.building.name}
              selectedOptions={[bundle.building.id]}
              onOptionSelect={(_, d) => d.optionValue && onSelectBuilding(d.optionValue)}
              style={{minWidth: 165, maxWidth: 210}}
              aria-label="Select Building"
            >
              {(buildings.length > 0 ? buildings : [bundle.building]).map((b) => (
                <Option key={b.id} value={b.id} text={b.name}>
                  {`${b.code} — ${b.name}`}
                </Option>
              ))}
            </Dropdown>
            <Tooltip content="Add New Building" relationship="label">
              <Button
                size="small"
                appearance="subtle"
                icon={<Add24Regular />}
                aria-label="Add Building"
                disabled={!canEdit}
                onClick={() => openBuildingModal('create')}
              />
            </Tooltip>
            <Tooltip content="Edit Building Origin & Details" relationship="label">
              <Button
                size="small"
                appearance="subtle"
                icon={<Building24Regular />}
                aria-label="Edit Building"
                disabled={!canEdit}
                onClick={() => openBuildingModal('edit')}
              />
            </Tooltip>
          </div>

          <span style={{color: tokens.colorNeutralForeground4}} aria-hidden="true">›</span>

          {/* Floor Selector + CRUD */}
          <div className="flex items-center gap-1">
            <Dropdown
              size="small"
              appearance="filled-lighter"
              value={activeFloor ? `${activeFloor.levelCode} — ${activeFloor.name.split(',').pop()?.trim() || activeFloor.name}` : 'Select Floor'}
              selectedOptions={activeFloor ? [activeFloor.levelCode] : []}
              onOptionSelect={(_, d) => d.optionValue && setActiveFloorCode(d.optionValue)}
              style={{minWidth: 155, maxWidth: 205}}
              aria-label="Select Floor"
            >
              {sortedFloors.map((fl) => (
                <Option key={fl.id} value={fl.levelCode} text={`${fl.levelCode} — ${fl.name}`}>
                  {`${fl.levelCode} (${fl.elevationM.toFixed(1)}m) — ${fl.name}`}
                </Option>
              ))}
            </Dropdown>
            <Tooltip content="Add Floor Level" relationship="label">
              <Button
                size="small"
                appearance="subtle"
                icon={<Add24Regular />}
                aria-label="Add Floor"
                disabled={!canEdit}
                onClick={() => openFloorModal('create')}
              />
            </Tooltip>
            <Tooltip content="Edit Floor Elevation & Pressure" relationship="label">
              <Button
                size="small"
                appearance="subtle"
                icon={<Edit24Regular />}
                aria-label="Edit Floor"
                disabled={!activeFloor || !canEdit}
                onClick={() => openFloorModal('edit')}
              />
            </Tooltip>
            <Tooltip content="Delete Active Floor" relationship="label">
              <Button
                size="small"
                appearance="subtle"
                icon={<Delete24Regular />}
                aria-label="Delete Floor"
                disabled={!activeFloor || bundle.floors.length <= 1 || !canEdit}
                onClick={handleDeleteActiveFloor}
              />
            </Tooltip>
          </div>

          <Toolbar
            size="small"
            aria-label="CAD Spatial Editing Tools"
            className="hidden 2xl:flex"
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
              {id: 'anchor' as const, label: 'Anchor', icon: <QrCode24Regular style={{width: 16, height: 16}} />},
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

        <div className="flex items-center gap-1.5 shrink-0">
          <input ref={cadInputRef} type="file" accept=".svg,.png,.jpg,.jpeg,.dxf" className="hidden" onChange={handleUploadCad} />
          <Tooltip content="Upload CAD floor plan (SVG, DXF, PNG, JPG)" relationship="label">
            <Button size="small" appearance="subtle" icon={<ArrowUpload24Regular />} disabled={!canEdit} onClick={() => cadInputRef.current?.click()}>
              CAD
            </Button>
          </Tooltip>
          <Tooltip content="Auto-extract 3D collision walls from uploaded CAD" relationship="label">
            <Button
              size="small"
              appearance="outline"
              icon={<Wand24Regular />}
              disabled={!canEdit || !activeFloor?.cadAssetKey || extractingWalls}
              onClick={handleExtractWalls}
            >
              {extractingWalls ? 'Extracting...' : 'Extract 3D Walls'}
            </Button>
          </Tooltip>
          <Button size="small" appearance={view3D ? 'primary' : 'outline'} icon={<Cube24Regular />} onClick={() => setView3D((v) => !v)}>
            {view3D ? '2D View' : '3D Extrude'}
          </Button>
          <Button
            size="small"
            appearance="primary"
            shape="rounded"
            icon={<CheckmarkCircle24Regular />}
            disabled={!canEdit}
            onClick={handleValidateGraph}
            style={{boxShadow: '0 3px 10px rgba(107, 45, 158, 0.24)'}}
          >
            Validate
          </Button>
        </div>
      </header>

      {/* Secondary compact tool row for viewports narrower than 2XL */}
      <div
        className="2xl:hidden px-4 py-1.5 flex items-center justify-between gap-2 shrink-0"
        style={{
          backgroundColor: tokens.colorNeutralBackground2,
          borderBottom: `1px solid ${tokens.colorNeutralStroke2}`,
        }}
      >
        <div className="flex items-center gap-1.5 flex-wrap">
          {[
            {id: 'helmert' as const, label: '2-Point Helmert', icon: <AnchorIcon className="w-3.5 h-3.5" />},
            {id: 'wall' as const, label: 'Wall Polygon', icon: <ShapeIntersect24Regular style={{width: 15, height: 15}} />},
            {id: 'graph' as const, label: 'Nav Graph', icon: <Share24Regular style={{width: 15, height: 15}} />},
            {id: 'anchor' as const, label: 'QR / Wi-Fi Anchor', icon: <QrCode24Regular style={{width: 15, height: 15}} />},
          ].map((tool) => {
            const active = activeTool === tool.id;
            return (
              <ToggleButton
                key={tool.id}
                size="small"
                appearance={active ? 'primary' : 'subtle'}
                checked={active}
                icon={tool.icon}
                onClick={() => {
                  setActiveTool(tool.id);
                  setPendingWallPts([]);
                }}
              >
                {tool.label}
              </ToggleButton>
            );
          })}
        </div>
        {activeTool === 'anchor' && (
          <div className="flex items-center gap-1">
            <Button
              size="small"
              appearance={newAnchorType === 'qr' ? 'primary' : 'outline'}
              icon={<QrCode24Regular style={{width: 14, height: 14}} />}
              onClick={() => setNewAnchorType('qr')}
            >
              QR
            </Button>
            <Button
              size="small"
              appearance={newAnchorType === 'wifi' ? 'primary' : 'outline'}
              icon={<Wifi124Regular style={{width: 14, height: 14}} />}
              onClick={() => setNewAnchorType('wifi')}
            >
              Wi-Fi
            </Button>
          </div>
        )}
      </div>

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
            ) : activeFloor ? (
              <>
                <FloorMapCanvas
                  mode="studio"
                  building={bundle.building}
                  floor={activeFloor}
                  floors={bundle.floors}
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
                    setPendingConnectFromId(null);
                    setSelectedAnchorId(a.id);
                    setSelectedNodeId(null);
                    setSelectedWallId(null);
                  }}
                  onSelectWall={(w) => {
                    setPendingConnectFromId(null);
                    setSelectedWallId(w.id);
                    setSelectedNodeId(null);
                    setSelectedAnchorId(null);
                  }}
                  onCanvasClickMeters={handleCanvasClickMeters}
                  onFinishWallPolygon={() => finishWallPolygon()}
                />

                {/* Top-right context action bars for Wall Polygon, Cross-Floor Link, or Anchor mode */}
                <div className="absolute top-3 right-3 z-20 flex flex-col items-end gap-2">
                  {activeTool === 'wall' && pendingWallPts.length > 0 && (
                    <div
                      className="px-3 py-1.5 rounded-xl flex items-center gap-2 text-xs"
                      style={{
                        backgroundColor: 'rgba(255, 255, 255, 0.96)',
                        border: `1px solid ${tokens.colorNeutralStroke2}`,
                        boxShadow: tokens.shadow4,
                      }}
                    >
                      <span className="font-semibold tabular-nums" style={{color: IPS_TOKENS.wallRedStroke}}>
                        Wall: {pendingWallPts.length} pts
                      </span>
                      <Button
                        size="small"
                        appearance="primary"
                        disabled={pendingWallPts.length < 3}
                        onClick={() => finishWallPolygon()}
                      >
                        Finish Wall
                      </Button>
                      <Button
                        size="small"
                        appearance="subtle"
                        onClick={() => setPendingWallPts((prev) => prev.slice(0, -1))}
                      >
                        Undo
                      </Button>
                      <Button size="small" appearance="subtle" onClick={() => setPendingWallPts([])}>
                        Cancel
                      </Button>
                    </div>
                  )}

                  {pendingConnectFromNode && (
                    <div
                      className="px-3 py-1.5 rounded-xl flex items-center gap-2 text-xs"
                      style={{
                        backgroundColor: 'rgba(255, 255, 255, 0.96)',
                        border: `1px solid ${IPS_TOKENS.brandPrimary}`,
                        boxShadow: tokens.shadow4,
                      }}
                    >
                      <span className="font-semibold" style={{color: IPS_TOKENS.brandPrimary}}>
                        Linking from {pendingConnectFromNode.code} ({floorById.get(pendingConnectFromNode.floorId)?.levelCode}) → click any node (any floor)
                      </span>
                      <Dropdown
                        size="small"
                        value={pendingEdgeType === 'auto' ? 'Auto Edge' : pendingEdgeType}
                        selectedOptions={[pendingEdgeType]}
                        onOptionSelect={(_, d) =>
                          d.optionValue && setPendingEdgeType(d.optionValue as 'auto' | NavEdge['edgeType'])
                        }
                        style={{minWidth: 105}}
                      >
                        <Option value="auto">Auto Edge</Option>
                        <Option value="walkway">walkway</Option>
                        <Option value="stairs">stairs</Option>
                        <Option value="elevator">elevator</Option>
                      </Dropdown>
                      <Button size="small" appearance="subtle" onClick={() => setPendingConnectFromId(null)}>
                        Cancel
                      </Button>
                    </div>
                  )}

                  {activeTool === 'anchor' && (
                    <div
                      className="hidden 2xl:flex px-2.5 py-1.5 rounded-xl items-center gap-1.5 text-xs"
                      style={{
                        backgroundColor: 'rgba(255, 255, 255, 0.96)',
                        border: `1px solid ${tokens.colorNeutralStroke2}`,
                        boxShadow: tokens.shadow4,
                      }}
                    >
                      <span className="font-medium pr-1" style={{color: tokens.colorNeutralForeground3}}>
                        Place:
                      </span>
                      <Button
                        size="small"
                        appearance={newAnchorType === 'qr' ? 'primary' : 'subtle'}
                        icon={<QrCode24Regular style={{width: 14, height: 14}} />}
                        onClick={() => setNewAnchorType('qr')}
                      >
                        QR Marker
                      </Button>
                      <Button
                        size="small"
                        appearance={newAnchorType === 'wifi' ? 'primary' : 'subtle'}
                        icon={<Wifi124Regular style={{width: 14, height: 14}} />}
                        onClick={() => setNewAnchorType('wifi')}
                      >
                        Wi-Fi AP
                      </Button>
                    </div>
                  )}
                </div>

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
            ) : null}
          </div>
        </div>

        <aside
          className="w-[356px] shrink-0 flex flex-col overflow-hidden"
          style={FLUENT_SURFACES.elevatedCard}
        >
          <div
            className="px-4 py-3 flex items-center justify-between gap-2 shrink-0"
            style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}
          >
            <div className="flex items-center gap-2">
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
            {activeFloor && (
              <span className="text-[11px] font-mono tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                {cadW}×{cadH}px
              </span>
            )}
          </div>

          <div className="flex-1 overflow-y-auto px-4 py-3.5 flex flex-col gap-3.5">
            {activeFloor && (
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
                    Reference Point 1 ({p1Px.x}, {p1Px.y} px)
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
                    Reference Point 2 ({p2Px.x}, {p2Px.y} px)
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
            )}

            <Divider />

            <section className="flex flex-col gap-2">
              {selectedNode ? (
                <>
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-2 text-[13px] font-semibold min-w-0" style={{color: tokens.colorNeutralForeground1}}>
                      <span className="w-2.5 h-2.5 rounded-full shrink-0" style={{backgroundColor: IPS_TOKENS.brandPrimary}} />
                      <span className="truncate">Node: {selectedNode.code}</span>
                    </div>
                    <Button
                      size="small"
                      appearance={pendingConnectFromId === selectedNode.id ? 'primary' : 'subtle'}
                      onClick={() => setPendingConnectFromId((prev) => (prev === selectedNode.id ? null : selectedNode.id))}
                      style={{minWidth: 'auto', paddingInline: 8, fontSize: 11, fontWeight: 600}}
                    >
                      {pendingConnectFromId === selectedNode.id ? 'Click Target...' : '+ Link Edge'}
                    </Button>
                  </div>

                  <div className="flex flex-col gap-2 pt-0.5">
                    <div className="grid grid-cols-2 gap-2">
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Node Type</Label>
                        <Dropdown
                          size="small"
                          appearance="filled-lighter"
                          value={nodeType}
                          selectedOptions={[nodeType]}
                          onOptionSelect={(_, d) => d.optionValue && setNodeType(d.optionValue as NavNode['nodeType'])}
                          style={{minWidth: 0, width: '100%'}}
                        >
                          {NODE_TYPES.map((nt) => (
                            <Option key={nt} value={nt}>
                              {nt}
                            </Option>
                          ))}
                        </Dropdown>
                      </div>
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Connector Group</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={nodeConnectorGroup}
                          onChange={(_, d) => setNodeConnectorGroup(d.value)}
                          placeholder={nodeType === 'stairs' || nodeType === 'elevator' ? 'CORE-A' : 'Optional'}
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                    </div>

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
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                    </div>

                    <div className="grid grid-cols-2 gap-2">
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>X (m)</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={nodeX}
                          onChange={(_, d) => setNodeX(d.value)}
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Y (m)</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={nodeY}
                          onChange={(_, d) => setNodeY(d.value)}
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                    </div>

                    <div className="pt-1 flex flex-col gap-1.5">
                      <div className="text-[11px] font-semibold" style={{color: tokens.colorNeutralForeground2}}>
                        Connected Edges ({selectedNodeEdges.length})
                      </div>
                      {selectedNodeEdges.length === 0 ? (
                        <div className="text-[11px]" style={{color: tokens.colorNeutralForeground3}}>
                          No edges yet. Use + Link Edge then click a destination node (same or other floor).
                        </div>
                      ) : (
                        <div className="flex flex-col gap-1.5">
                          {selectedNodeEdges.map((edge) => {
                            const otherId = edge.fromNodeId === selectedNode.id ? edge.toNodeId : edge.fromNodeId;
                            const otherNode = nodeById.get(otherId);
                            const otherFloor = otherNode ? floorById.get(otherNode.floorId) : undefined;
                            const isCrossFloor = Boolean(otherNode && otherNode.floorId !== selectedNode.floorId);
                            return (
                              <div
                                key={edge.id}
                                className="p-2 rounded-lg flex flex-col gap-1.5"
                                style={{
                                  backgroundColor: tokens.colorNeutralBackground2,
                                  border: `1px solid ${tokens.colorNeutralStroke2}`,
                                }}
                              >
                                <div className="flex items-center justify-between gap-1 text-xs">
                                  <span className="font-semibold truncate" style={{color: tokens.colorNeutralForeground1}}>
                                    {otherNode?.code || otherId}{' '}
                                    {isCrossFloor && (
                                      <span style={{color: IPS_TOKENS.brandPrimary}}>
                                        ↕ {otherFloor?.levelCode || '?'}
                                      </span>
                                    )}
                                  </span>
                                  <Button
                                    size="small"
                                    appearance="subtle"
                                    icon={<Delete24Regular style={{width: 14, height: 14}} />}
                                    aria-label="Delete edge"
                                    onClick={() => handleDeleteEdge(edge.id)}
                                  />
                                </div>
                                <div className="flex items-center justify-between gap-2">
                                  <Dropdown
                                    size="small"
                                    appearance="filled-lighter"
                                    value={edge.edgeType}
                                    selectedOptions={[edge.edgeType]}
                                    onOptionSelect={(_, d) =>
                                      d.optionValue &&
                                      handleUpdateEdge(edge, {edgeType: d.optionValue as NavEdge['edgeType']})
                                    }
                                    style={{minWidth: 105}}
                                  >
                                    {EDGE_TYPES.map((et) => (
                                      <Option key={et} value={et}>
                                        {et}
                                      </Option>
                                    ))}
                                  </Dropdown>
                                  <Checkbox
                                    label="Bidirectional"
                                    checked={edge.bidirectional}
                                    onChange={(_, d) => handleUpdateEdge(edge, {bidirectional: Boolean(d.checked)})}
                                    style={{fontSize: 11}}
                                  />
                                </div>
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  </div>
                </>
              ) : selectedAnchor ? (
                <div className="flex flex-col gap-2">
                  <div className="text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                    Anchor: {selectedAnchor.code}
                  </div>
                  <div className="grid grid-cols-2 gap-2">
                    <Button
                      size="small"
                      appearance={anchType === 'qr' ? 'primary' : 'outline'}
                      icon={<QrCode24Regular style={{width: 14, height: 14}} />}
                      onClick={() => setAnchType('qr')}
                    >
                      QR Marker
                    </Button>
                    <Button
                      size="small"
                      appearance={anchType === 'wifi' ? 'primary' : 'outline'}
                      icon={<Wifi124Regular style={{width: 14, height: 14}} />}
                      onClick={() => setAnchType('wifi')}
                    >
                      Wi-Fi AP
                    </Button>
                  </div>
                  <div className="grid grid-cols-2 gap-2">
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Code</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={anchCode}
                        onChange={(_, d) => setAnchCode(d.value)}
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Heading (°)</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={anchHeading}
                        onChange={(_, d) => setAnchHeading(d.value)}
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Label</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={anchLabel}
                      onChange={(_, d) => setAnchLabel(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                  {anchType === 'wifi' && (
                    <div className="grid grid-cols-3 gap-2">
                      <div className="col-span-2 flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>AP BSSID</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={anchBssid}
                          onChange={(_, d) => setAnchBssid(d.value)}
                          placeholder="AA:BB:CC:DD:EE:FF"
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                      <div className="flex flex-col gap-1 min-w-0">
                        <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Tx (dBm)</Label>
                        <Input
                          size="small"
                          appearance="filled-lighter"
                          value={anchTxPower}
                          onChange={(_, d) => setAnchTxPower(d.value)}
                          root={COMPACT_INPUT_ROOT_PROPS}
                          style={COMPACT_INPUT_STYLE}
                          input={COMPACT_NATIVE_INPUT_PROPS}
                        />
                      </div>
                    </div>
                  )}
                  <div className="grid grid-cols-2 gap-2">
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>X (m)</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={anchX}
                        onChange={(_, d) => setAnchX(d.value)}
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Y (m)</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={anchY}
                        onChange={(_, d) => setAnchY(d.value)}
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                  </div>
                </div>
              ) : selectedWall ? (
                <div className="flex flex-col gap-2">
                  <div className="flex items-center justify-between">
                    <span className="text-[13px] font-semibold" style={{color: IPS_TOKENS.wallRedStroke}}>
                      Wall: {selectedWall.label}
                    </span>
                    <span className="text-[11px] font-mono tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                      {selectedWall.points.length} vertices
                    </span>
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Wall Label</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={wallLabel}
                      onChange={(_, d) => setWallLabel(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                    />
                  </div>
                  <div className="grid grid-cols-2 gap-2 items-end">
                    <div className="flex flex-col gap-1 min-w-0">
                      <Label size="small" style={{fontSize: 11, color: tokens.colorNeutralForeground3}}>Buffer (m)</Label>
                      <Input
                        size="small"
                        appearance="filled-lighter"
                        value={wallBuffer}
                        onChange={(_, d) => setWallBuffer(d.value)}
                        root={COMPACT_INPUT_ROOT_PROPS}
                        style={COMPACT_INPUT_STYLE}
                        input={COMPACT_NATIVE_INPUT_PROPS}
                      />
                    </div>
                    <Switch
                      checked={wallStrict}
                      onChange={(_, d) => setWallStrict(d.checked)}
                      label={<span className="text-xs">Strict Cull</span>}
                    />
                  </div>
                </div>
              ) : (
                <div className="text-xs" style={{color: tokens.colorNeutralForeground3}}>
                  Click any navigation node, anchor, or wall polygon on the canvas to inspect or edit.
                </div>
              )}
            </section>

            <Divider />

            <section className="flex flex-col gap-1.5">
              <div className="flex items-center gap-1.5 text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                <span className="w-3 h-3 rounded-xs bg-[#FDF3F4] border border-[#D13438] inline-block" />
                <span>Floor Spatial Summary</span>
              </div>
              <div className="grid grid-cols-2 gap-y-1 text-xs">
                <span style={{color: tokens.colorNeutralForeground3}}>Elevation / Ceiling:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  {activeFloor ? `${activeFloor.elevationM.toFixed(1)}m / ${activeFloor.heightM.toFixed(1)}m` : '—'}
                </span>
                <span style={{color: tokens.colorNeutralForeground3}}>Baro Baseline:</span>
                <span className="text-right font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  {activeFloor ? `${activeFloor.baselinePressureHpa.toFixed(2)} hPa` : '—'}
                </span>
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
            <Button appearance="outline" shape="rounded" onClick={handleDeleteSelected} disabled={!canEdit || (!selectedNode && !selectedAnchor && !selectedWall)}>
              {selectedAnchor ? 'Delete Anchor' : selectedWall ? 'Delete Wall' : 'Delete Node'}
            </Button>
            <Button appearance="primary" shape="rounded" onClick={handleSaveChanges} disabled={!canEdit || saving || !activeFloor}>
              {saving ? 'Saving...' : 'Save Changes'}
            </Button>
          </div>
        </aside>
      </div>

      {/* Building Create / Edit Dialog */}
      <Dialog
        open={Boolean(buildingModal)}
        modalType="modal"
        inertTrapFocus
        onOpenChange={(_, d) => !d.open && setBuildingModal(null)}
      >
        <DialogSurface style={{maxWidth: 440, borderRadius: '16px'}}>
          <DialogBody>
            <DialogTitle>{buildingModal?.mode === 'edit' ? 'Edit Building Origin' : 'Create Building'}</DialogTitle>
            <DialogContent>
              <form onSubmit={handleSaveBuilding} className="flex flex-col gap-3 pt-2">
                <div className="grid grid-cols-3 gap-2">
                  <div className="col-span-2 flex flex-col gap-1 min-w-0">
                    <Label size="small">Building Name</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={bName}
                      onChange={(_, d) => setBName(d.value)}
                      placeholder="Logistics Hub C"
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Code</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={bCode}
                      onChange={(_, d) => setBCode(d.value)}
                      placeholder="HUB-C"
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                </div>
                <div className="grid grid-cols-3 gap-2">
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Origin Lat</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={bLat}
                      onChange={(_, d) => setBLat(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Origin Lng</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={bLng}
                      onChange={(_, d) => setBLng(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Rotation (°)</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={bRot}
                      onChange={(_, d) => setBRot(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                </div>
                <div className="flex justify-end gap-2 pt-2">
                  <Button type="button" appearance="outline" onClick={() => setBuildingModal(null)}>
                    Cancel
                  </Button>
                  <Button type="submit" appearance="primary">
                    {buildingModal?.mode === 'edit' ? 'Save Building' : 'Create Building'}
                  </Button>
                </div>
              </form>
            </DialogContent>
          </DialogBody>
        </DialogSurface>
      </Dialog>

      {/* Floor Create / Edit Dialog */}
      <Dialog
        open={Boolean(floorModal)}
        modalType="modal"
        inertTrapFocus
        onOpenChange={(_, d) => !d.open && setFloorModal(null)}
      >
        <DialogSurface style={{maxWidth: 440, borderRadius: '16px'}}>
          <DialogBody>
            <DialogTitle>{floorModal?.mode === 'edit' ? `Edit Floor ${floorModal.floor?.levelCode}` : 'Add Floor Level'}</DialogTitle>
            <DialogContent>
              <form onSubmit={handleSaveFloor} className="flex flex-col gap-3 pt-2">
                <div className="grid grid-cols-3 gap-2">
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Level Code</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={fLevelCode}
                      onChange={(_, d) => setFLevelCode(d.value)}
                      placeholder="3F / B1"
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="col-span-2 flex flex-col gap-1 min-w-0">
                    <Label size="small">Floor Name</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={fName}
                      onChange={(_, d) => setFName(d.value)}
                      placeholder="Engineering Lab Wing"
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                </div>
                <div className="grid grid-cols-3 gap-2">
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Elevation (m)</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={fElev}
                      onChange={(_, d) => {
                        setFElev(d.value);
                        const num = Number.parseFloat(d.value);
                        if (!fPressureTouched && Number.isFinite(num)) {
                          setFPressure(estimatePressureFromElevation(num).toFixed(2));
                        }
                      }}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Ceiling (m)</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={fHeight}
                      onChange={(_, d) => setFHeight(d.value)}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                  <div className="flex flex-col gap-1 min-w-0">
                    <Label size="small">Baro (hPa)</Label>
                    <Input
                      size="small"
                      appearance="filled-lighter"
                      value={fPressure}
                      onChange={(_, d) => {
                        setFPressureTouched(true);
                        setFPressure(d.value);
                      }}
                      root={COMPACT_INPUT_ROOT_PROPS}
                      style={COMPACT_INPUT_STYLE}
                      input={COMPACT_NATIVE_INPUT_PROPS}
                      required
                    />
                  </div>
                </div>
                <div className="flex justify-end gap-2 pt-2">
                  <Button type="button" appearance="outline" onClick={() => setFloorModal(null)}>
                    Cancel
                  </Button>
                  <Button type="submit" appearance="primary">
                    {floorModal?.mode === 'edit' ? 'Save Floor' : 'Add Floor'}
                  </Button>
                </div>
              </form>
            </DialogContent>
          </DialogBody>
        </DialogSurface>
      </Dialog>
    </div>
  );
}
