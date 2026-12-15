import {useEffect, useMemo, useState, type ReactNode} from 'react';
import {Dialog, DialogBody, DialogContent, DialogSurface} from '@fluentui/react-components';
import {
  CompassNorthwest24Regular,
  Dismiss24Regular,
  Map24Regular,
  QrCode24Regular,
  TargetEdit24Regular,
} from '@fluentui/react-icons';
import {Anchor as AnchorIcon, Footprints} from 'lucide-react';
import {ipsApi} from '../api/client';
import type {Anchor, BuildingBundle, NavNode} from '../types/ips';

interface MobilePreviewModalProps {
  open: boolean;
  bundle: BuildingBundle | null;
  onClose: () => void;
}

type MobileTab = 'ar' | 'anchors' | 'calibrate';

function computeAStarPath(bundle: BuildingBundle | null, fromX: number, fromY: number, floorCode: string, targetNodeId: string) {
  if (!bundle || bundle.nodes.length === 0) {
    return {distanceM: 0, etaMin: 0, arrival: '--:--', nextDistM: 0, maneuver: 'Select destination', path: [] as NavNode[]};
  }
  const floorId = bundle.floors.find((f) => f.levelCode === floorCode)?.id;
  const floorNodes = bundle.nodes.filter((n) => !floorId || n.floorId === floorId);
  if (floorNodes.length === 0) {
    return {distanceM: 0, etaMin: 0, arrival: '--:--', nextDistM: 0, maneuver: 'No floor nodes', path: [] as NavNode[]};
  }

  let start = floorNodes[0];
  let bestD = Infinity;
  for (const n of floorNodes) {
    const d = Math.hypot(n.xM - fromX, n.yM - fromY);
    if (d < bestD) {
      bestD = d;
      start = n;
    }
  }
  const goal = bundle.nodes.find((n) => n.id === targetNodeId) || floorNodes[floorNodes.length - 1];
  const nodeMap = new Map(bundle.nodes.map((n) => [n.id, n]));
  const adj = new Map<string, {id: string; cost: number}[]>();
  for (const e of bundle.edges) {
    const a = nodeMap.get(e.fromNodeId);
    const b = nodeMap.get(e.toNodeId);
    if (!a || !b) continue;
    const cost = Math.hypot(a.xM - b.xM, a.yM - b.yM) * e.costWeight;
    adj.set(a.id, [...(adj.get(a.id) || []), {id: b.id, cost}]);
    if (e.bidirectional) adj.set(b.id, [...(adj.get(b.id) || []), {id: a.id, cost}]);
  }

  const g = new Map<string, number>([[start.id, 0]]);
  const came = new Map<string, string>();
  const open = new Set<string>([start.id]);

  while (open.size > 0) {
    let curr = '';
    let bestF = Infinity;
    for (const id of open) {
      const n = nodeMap.get(id)!;
      const f = (g.get(id) ?? Infinity) + Math.hypot(n.xM - goal.xM, n.yM - goal.yM);
      if (f < bestF) {
        bestF = f;
        curr = id;
      }
    }
    if (!curr || curr === goal.id) break;
    open.delete(curr);
    for (const nb of adj.get(curr) || []) {
      const alt = (g.get(curr) ?? Infinity) + nb.cost;
      if (alt < (g.get(nb.id) ?? Infinity)) {
        came.set(nb.id, curr);
        g.set(nb.id, alt);
        open.add(nb.id);
      }
    }
  }

  const path: NavNode[] = [];
  let c: string | undefined = goal.id;
  while (c) {
    const n = nodeMap.get(c);
    if (n) path.push(n);
    c = came.get(c);
  }
  path.reverse();

  let total = bestD;
  for (let i = 0; i < path.length - 1; i++) {
    total += Math.hypot(path[i + 1].xM - path[i].xM, path[i + 1].yM - path[i].yM);
  }
  const distanceM = Math.max(1, Math.round(total));
  const etaMin = Math.max(1, Math.round(distanceM / 64));
  const etaDate = new Date(Date.now() + etaMin * 60000);
  const arrival = `${String(etaDate.getHours()).padStart(2, '0')}:${String(etaDate.getMinutes()).padStart(2, '0')}`;
  const firstSeg = path.length >= 2 ? Math.round(Math.hypot(path[1].xM - path[0].xM, path[1].yM - path[0].yM)) : distanceM;
  const maneuver = path.length >= 3 ? `Head to ${path[1].label}` : `Proceed to ${goal.label}`;
  return {distanceM, etaMin, arrival, nextDistM: Math.max(1, firstSeg), maneuver, path};
}

export function MobilePreviewModal({open, bundle, onClose}: MobilePreviewModalProps) {
  const [screen, setScreen] = useState<MobileTab>('calibrate');
  const [weinbergK, setWeinbergK] = useState(0.48);
  const [stepLen, setStepLen] = useState(0.68);
  const [yawDeg, setYawDeg] = useState(142.4);
  const [baroHpa, setBaroHpa] = useState(1012.4);
  const [floorCode, setFloorCode] = useState<'GF' | '1F' | '2F'>('2F');
  const [xM, setXM] = useState(34.6);
  const [yM, setYM] = useState(17.8);
  const [calibrating, setCalibrating] = useState(false);
  const [statusBanner, setStatusBanner] = useState('');
  const [arViewMode, setArViewMode] = useState<'ar' | '2d'>('ar');
  const [targetNodeId, setTargetNodeId] = useState<string>('node-2f-server');

  const destinationNodes = useMemo(
    () => (bundle?.nodes || []).filter((n) => n.nodeType === 'room' || n.nodeType === 'entrance'),
    [bundle],
  );

  const floorObj = useMemo(
    () => bundle?.floors.find((f) => f.levelCode === floorCode),
    [bundle, floorCode],
  );

  const floorAnchors = useMemo(
    () => (bundle?.anchors || []).filter((a) => !floorObj || a.floorId === floorObj.id),
    [bundle, floorObj],
  );

  const wifiCount = useMemo(
    () => floorAnchors.filter((a) => a.anchorType === 'wifi').length,
    [floorAnchors],
  );

  const route = useMemo(
    () => computeAStarPath(bundle, xM, yM, floorCode, targetNodeId),
    [bundle, xM, yM, floorCode, targetNodeId],
  );

  const activeGoal = useMemo(
    () => destinationNodes.find((n) => n.id === targetNodeId) || destinationNodes[0],
    [destinationNodes, targetNodeId],
  );

  useEffect(() => {
    if (!open || !floorObj) return;
    setBaroHpa(floorObj.baselinePressureHpa);
  }, [floorObj, open]);

  const sendUplink = async (opts?: {qrRelockCode?: string; nx?: number; ny?: number; nyaw?: number; nk?: number; nstep?: number}) => {
    const px = opts?.nx ?? xM;
    const py = opts?.ny ?? yM;
    const wifiRssi: Record<string, number> = {};
    for (const a of floorAnchors.filter((an) => an.anchorType === 'wifi').slice(0, 3)) {
      const dist = Math.max(1, Math.hypot(px - a.xM, py - a.yM));
      wifiRssi[a.code] = Math.round(a.txPowerDbm - 20 * Math.log10(dist));
    }
    try {
      await ipsApi.sendTelemetryUplink({
        deviceCode: 'DEV-04',
        floorCode,
        mode: opts?.qrRelockCode ? 'QR+PF' : 'PDR+PF',
        xM: px,
        yM: py,
        headingDeg: opts?.nyaw ?? yawDeg,
        accuracyM: opts?.qrRelockCode ? 0.25 : 0.82,
        particleConfidence: opts?.qrRelockCode ? 99.4 : 96.4,
        weinbergK: opts?.nk ?? weinbergK,
        stepLengthM: opts?.nstep ?? stepLen,
        baroHpa,
        imuAccelRms: 1.42,
        wifiApCount: wifiCount,
        gnssState: 'Standby',
        batteryPct: 78,
        qrRelockCode: opts?.qrRelockCode,
        wifiRssi,
      });
    } catch {
      // ignore if session expired
    }
  };

  const handleRunWalkCalibration = async () => {
    setCalibrating(true);
    setStatusBanner('Measuring 10m walk cadence...');
    await new Promise((r) => setTimeout(r, 500));
    const newK = 0.49;
    const newStep = 0.71;
    setWeinbergK(newK);
    setStepLen(newStep);
    setCalibrating(false);
    setStatusBanner(`Calibrated 10m walk • K=${newK.toFixed(2)}, Step=${newStep.toFixed(2)}m`);
    await sendUplink({nk: newK, nstep: newStep});
  };

  const handleQrReset = async (anchor?: Anchor) => {
    const targetAnchor = anchor || floorAnchors.find((a) => a.anchorType === 'qr');
    if (!targetAnchor) return;
    setXM(targetAnchor.xM);
    setYM(targetAnchor.yM);
    setYawDeg(targetAnchor.headingDeg);
    setStatusBanner(`QR Anchor locked: ${targetAnchor.code} (${targetAnchor.label})`);
    await sendUplink({
      qrRelockCode: targetAnchor.code,
      nx: targetAnchor.xM,
      ny: targetAnchor.yM,
      nyaw: targetAnchor.headingDeg,
    });
  };

  const handleSimulateStep = async () => {
    const rad = (yawDeg * Math.PI) / 180;
    const nx = Math.round((xM + Math.sin(rad) * stepLen) * 100) / 100;
    const ny = Math.round((yM - Math.cos(rad) * stepLen) * 100) / 100;
    setXM(nx);
    setYM(ny);
    setStatusBanner(`Uplinked PDR step (${nx}m, ${ny}m) to Go backend`);
    await sendUplink({nx, ny});
  };

  return (
    <Dialog open={open} onOpenChange={(_, d) => !d.open && onClose()}>
      <DialogSurface style={{maxWidth: 420, padding: 0, borderRadius: 28, overflow: 'hidden', background: 'transparent', border: 'none', boxShadow: '0 24px 60px rgba(0,0,0,0.35)'}}>
        <DialogBody style={{padding: 0}}>
          <DialogContent style={{padding: 0}}>
            <div className="relative mx-auto w-[380px] rounded-[28px] overflow-hidden border-[6px] border-[#1E1C21] shadow-2xl">
              <div className="flex items-center justify-between px-4 py-2 bg-[#1E1C21] text-white text-xs">
                <span className="font-semibold">Field Terminal Uplink (DEV-04)</span>
                <button type="button" onClick={onClose} className="text-[#C8C6CE] hover:text-white cursor-pointer" aria-label="Close mobile terminal">
                  <Dismiss24Regular style={{width: 16, height: 16}} />
                </button>
              </div>

              {screen === 'ar' ? (
                <div className="relative h-[670px] w-full overflow-hidden bg-gradient-to-b from-[#2E2A33] via-[#3E3945] to-[#232028] text-white">
                  {arViewMode === 'ar' ? (
                    <svg viewBox="0 0 380 670" className="absolute inset-0 w-full h-full">
                      <polygon points="182,350 198,350 335,670 45,670" fill="rgba(142, 74, 214, 0.56)" />
                      {[
                        {y: 410, w: 12, sw: 2.2},
                        {y: 455, w: 18, sw: 2.8},
                        {y: 515, w: 26, sw: 3.4},
                        {y: 590, w: 36, sw: 4.2},
                      ].map((ch, idx) => (
                        <path
                          key={idx}
                          d={`M ${190 - ch.w} ${ch.y + ch.w * 0.5} L 190 ${ch.y} L ${190 + ch.w} ${ch.y + ch.w * 0.5}`}
                          fill="none"
                          stroke="#FFFFFF"
                          strokeWidth={ch.sw}
                          strokeLinecap="round"
                          strokeLinejoin="round"
                        />
                      ))}
                    </svg>
                  ) : (
                    <svg viewBox="0 0 76 44" className="absolute inset-0 w-full h-full bg-[#F5F3EE]">
                      {(bundle?.walls || [])
                        .filter((w) => !floorObj || w.floorId === floorObj.id)
                        .map((w) => (
                          <polygon
                            key={w.id}
                            points={w.points.map((p) => `${p.x},${p.y}`).join(' ')}
                            fill="rgba(229,72,77,0.22)"
                            stroke="#D94B5A"
                            strokeWidth="0.3"
                          />
                        ))}
                      {route.path.length >= 2 && (
                        <polyline
                          fill="none"
                          stroke="#6B2D9E"
                          strokeWidth="0.8"
                          points={route.path.map((n) => `${n.xM},${n.yM}`).join(' ')}
                        />
                      )}
                      <circle cx={xM} cy={yM} r="1.4" fill="#7719AA" />
                    </svg>
                  )}

                  <div className="relative z-10 mx-4 mt-4 p-3 rounded-[22px] bg-[#2B282E]/90 backdrop-blur-md border border-white/10 flex items-center gap-3.5 shadow-lg">
                    <div className="w-12 h-12 rounded-2xl bg-[#E8DDF7] flex items-center justify-center shrink-0">
                      <svg width="24" height="24" viewBox="0 0 24 24" fill="none">
                        <path d="M7 18V11C7 9.9 7.9 9 9 9H16M16 9L12.5 5.5M16 9L12.5 12.5" stroke="#6B2D9E" strokeWidth="2.8" strokeLinecap="round" strokeLinejoin="round" />
                      </svg>
                    </div>
                    <div className="min-w-0">
                      <div className="text-[22px] font-bold leading-tight tabular-nums">{route.nextDistM} <span className="text-sm font-semibold">m</span></div>
                      <div className="text-xs text-[#D9D7DE] truncate">{route.maneuver}</div>
                    </div>
                  </div>

                  <div className="absolute right-4 top-1/2 -translate-y-1/2 z-10 flex flex-col gap-1 p-1.5 rounded-[18px] bg-[#2B282E]/90 backdrop-blur-md border border-white/10 shadow-lg">
                    <button
                      type="button"
                      onClick={() => setArViewMode('2d')}
                      className={`w-10 h-10 rounded-xl flex items-center justify-center cursor-pointer ${arViewMode === '2d' ? 'bg-[#6B2D9E] text-white' : 'text-white/90 hover:bg-white/10'}`}
                      title="2D Blueprint"
                    >
                      <Map24Regular />
                    </button>
                    <button
                      type="button"
                      onClick={() => setArViewMode('ar')}
                      className={`w-10 h-10 rounded-xl flex items-center justify-center cursor-pointer ${arViewMode === 'ar' ? 'bg-[#6B2D9E] text-white' : 'text-white/70 hover:bg-white/10'}`}
                      title="AR View"
                    >
                      <CompassNorthwest24Regular />
                    </button>
                  </div>

                  <div className="absolute bottom-4 left-4 right-4 z-10 p-4 rounded-[24px] bg-[#2B282E]/94 backdrop-blur-md border border-white/10 shadow-xl">
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0">
                        <select
                          value={targetNodeId}
                          onChange={(e) => setTargetNodeId(e.target.value)}
                          className="bg-[#3A363F] text-white text-sm font-semibold rounded-lg px-2 py-1 border border-white/10 max-w-[210px]"
                        >
                          {destinationNodes.map((dn) => (
                            <option key={dn.id} value={dn.id}>
                              {dn.label}
                            </option>
                          ))}
                        </select>
                        <div className="text-xs text-[#C8C6CE] mt-1">
                          Floor {floorCode} • A* Live Route ({activeGoal?.code ?? 'DEST'})
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={() => setScreen('calibrate')}
                        className="px-4 py-1.5 rounded-full bg-[#E8DDF7] text-[#6B2D9E] text-xs font-bold cursor-pointer hover:bg-[#D9C8F0]"
                      >
                        Exit
                      </button>
                    </div>
                    <div className="grid grid-cols-3 gap-2.5 mt-4">
                      {[
                        {label: 'Arrival', val: route.arrival, unit: ''},
                        {label: 'Time', val: `${route.etaMin}`, unit: 'min'},
                        {label: 'Distance', val: `${route.distanceM}`, unit: 'm'},
                      ].map((m) => (
                        <div key={m.label} className="rounded-xl bg-[#3A363F]/80 px-3 py-2.5 border border-white/5">
                          <div className="text-[11px] text-[#C8C6CE]">{m.label}</div>
                          <div className="text-lg font-bold text-white mt-0.5 tabular-nums">
                            {m.val} {m.unit && <span className="text-xs font-normal text-[#D9D7DE]">{m.unit}</span>}
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
              ) : screen === 'anchors' ? (
                <div className="relative h-[670px] w-full bg-[#F5F3EE] text-[#1E1D21] flex flex-col justify-between p-4">
                  <div className="flex-1 min-h-0 flex flex-col">
                    <h3 className="text-[20px] font-semibold text-[#1E1D21]">SQLite Bundle Anchors ({floorCode})</h3>
                    <p className="text-xs text-[#6B6968] mb-3">Tap any QR anchor to trigger a real zero-drift pose uplink</p>
                    <div className="flex-1 overflow-y-auto space-y-2 pr-1">
                      {floorAnchors.map((a) => (
                        <button
                          key={a.id}
                          type="button"
                          onClick={() => a.anchorType === 'qr' && handleQrReset(a)}
                          className="w-full text-left rounded-2xl bg-white border border-[#E2DFD9] p-3 flex items-center justify-between hover:border-[#6B2D9E] cursor-pointer"
                        >
                          <div>
                            <div className="text-xs font-bold text-[#1E1D21]">{a.code} • {a.label}</div>
                            <div className="text-[11px] text-[#5C5E66]">
                              {a.anchorType === 'qr' ? `QR Pose (${a.xM}m, ${a.yM}m) • ${a.headingDeg}°` : `Wi-Fi ${a.bssid} (${a.txPowerDbm} dBm)`}
                            </div>
                          </div>
                          {a.anchorType === 'qr' && (
                            <span className="px-2 py-1 rounded-lg bg-[#E8DDF7] text-[#6B2D9E] text-[10px] font-bold">Lock</span>
                          )}
                        </button>
                      ))}
                    </div>
                  </div>
                  <BottomCapsuleNav active="anchors" onSelect={setScreen} />
                </div>
              ) : (
                <div className="relative h-[670px] w-full bg-[#F5F3EE] text-[#1E1D21] flex flex-col justify-between p-4 overflow-y-auto">
                  <div>
                    <div className="flex items-start justify-between mb-3">
                      <div>
                        <h3 className="text-[20px] font-semibold leading-tight text-[#1E1D21]">Sensor Fusion &amp; Engine</h3>
                        <p className="text-xs text-[#6B6968] mt-0.5">Live Uplink ({xM.toFixed(1)}m, {yM.toFixed(1)}m) • {floorCode}</p>
                      </div>
                      <select
                        value={floorCode}
                        onChange={(e) => setFloorCode(e.target.value as 'GF' | '1F' | '2F')}
                        className="px-2 py-1 rounded-lg bg-white border border-[#DCD8D0] text-xs font-semibold text-[#1E1D21]"
                      >
                        <option value="GF">GF</option>
                        <option value="1F">1F</option>
                        <option value="2F">2F</option>
                      </select>
                    </div>

                    <div className="rounded-[22px] bg-[#2B282E] text-white p-4 shadow-md">
                      <div className="flex items-center justify-between mb-3">
                        <span className="px-3 py-1 rounded-full bg-[#E8DDF7] text-[#5C1A8D] text-[11px] font-bold">50 Hz IMU Active</span>
                        <button
                          type="button"
                          onClick={handleSimulateStep}
                          className="text-[11px] font-semibold text-[#D9C8F0] hover:text-white cursor-pointer"
                        >
                          + Step Uplink
                        </button>
                      </div>
                      <div className="flex items-center justify-between gap-2 px-1">
                        <div>
                          <div className="text-[26px] font-bold tabular-nums leading-none">{weinbergK.toFixed(2)}</div>
                          <div className="text-xs text-[#D5D2DB] mt-1">Weinberg K</div>
                          <div className="text-[10px] text-[#9E9AA6]">Step Constant</div>
                        </div>
                        <div className="flex items-center gap-1.5">
                          <span className="w-7 border-t border-dashed border-white/25" />
                          <button
                            type="button"
                            onClick={() => setYawDeg((y) => (y + 45) % 360)}
                            className="w-8 h-8 rounded-full bg-[#7719AA]/25 border border-[#B06CE2]/40 flex items-center justify-center cursor-pointer"
                            title="Rotate Heading +45°"
                          >
                            <CompassNorthwest24Regular style={{width: 16, height: 16, color: '#D9C8F0'}} />
                          </button>
                          <span className="w-7 border-t border-dashed border-white/25" />
                        </div>
                        <div className="text-right">
                          <div className="text-[26px] font-bold tabular-nums leading-none">{yawDeg.toFixed(1)}°</div>
                          <div className="text-xs text-[#D5D2DB] mt-1">Gyro Yaw</div>
                          <div className="text-[10px] text-[#9E9AA6]">Current Heading</div>
                        </div>
                      </div>
                      <div className="grid grid-cols-4 gap-1 mt-4 pt-3 border-t border-white/10 text-center">
                        {[
                          {k: 'Mode', v: 'PDR+PF'},
                          {k: 'Particles', v: '250'},
                          {k: 'Wi-Fi APs', v: `${wifiCount}`},
                          {k: 'GNSS', v: 'Standby'},
                        ].map((s) => (
                          <div key={s.k}>
                            <div className="text-[10px] text-[#A9A5B2]">{s.k}</div>
                            <div className="text-xs font-semibold text-white mt-0.5 tabular-nums">{s.v}</div>
                          </div>
                        ))}
                      </div>
                      <div className="flex items-center gap-2 mt-4">
                        <button
                          type="button"
                          onClick={handleRunWalkCalibration}
                          disabled={calibrating}
                          className="flex-1 h-10 rounded-xl bg-[#F6F5F8] text-[#1E1D21] text-xs font-semibold flex items-center justify-center gap-2 hover:bg-white cursor-pointer"
                        >
                          <Footprints className="w-4 h-4" />
                          {calibrating ? 'Calibrating 10m Walk...' : 'Run 10m Walk Calibration'}
                        </button>
                        <button
                          type="button"
                          onClick={() => handleQrReset()}
                          className="w-10 h-10 rounded-xl bg-[#3A3640] border border-white/10 flex items-center justify-center text-[#D9C8F0] hover:bg-[#4A4552] cursor-pointer"
                          title="Lock Nearest QR Anchor"
                        >
                          <QrCode24Regular style={{width: 18, height: 18}} />
                        </button>
                      </div>
                    </div>

                    {statusBanner && (
                      <div className="mt-2 px-3 py-1.5 rounded-lg bg-[#E8DDF7] text-[#5C1A8D] text-[11px] font-medium">{statusBanner}</div>
                    )}

                    <div className="mt-4">
                      <div className="text-sm font-semibold text-[#1E1D21] mb-2">Calibration &amp; Anchors</div>
                      <div className="grid grid-cols-2 gap-2.5">
                        <button
                          type="button"
                          onClick={() => handleQrReset()}
                          className="rounded-2xl bg-[#EFEAF5] border border-[#E2D9EE] p-3.5 flex flex-col items-center justify-between text-center hover:border-[#6B2D9E] cursor-pointer"
                        >
                          <span className="text-xs font-semibold text-[#1E1D21]">QR Anchor Reset</span>
                          <QrCode24Regular style={{width: 48, height: 48, color: '#6B2D9E', margin: '10px 0'}} />
                          <span className="text-[11px] text-[#58565C]">Zero-drift DB reset</span>
                        </button>
                        <div className="flex flex-col gap-2.5">
                          <div className="rounded-2xl bg-[#FAF9F6] border border-[#E4E0D8] p-3">
                            <div className="text-xs font-semibold text-[#1E1D21]">Step Length</div>
                            <div className="text-xs text-[#4A484C] mt-1.5 tabular-nums">Auto: {stepLen.toFixed(2)} m</div>
                          </div>
                          <div className="rounded-2xl bg-[#FAF9F6] border border-[#E4E0D8] p-3">
                            <div className="text-xs font-semibold text-[#1E1D21]">Floor Baro</div>
                            <div className="text-xs text-[#4A484C] mt-1.5 tabular-nums">{floorCode} • {baroHpa.toFixed(1)} hPa</div>
                          </div>
                        </div>
                      </div>
                    </div>
                  </div>

                  <BottomCapsuleNav active="calibrate" onSelect={setScreen} />
                </div>
              )}
            </div>
          </DialogContent>
        </DialogBody>
      </DialogSurface>
    </Dialog>
  );
}

function BottomCapsuleNav({active, onSelect}: {active: MobileTab; onSelect: (tab: MobileTab) => void}) {
  const tabs: {id: MobileTab; label: string; icon: ReactNode}[] = [
    {id: 'ar', label: 'AR Nav', icon: <CompassNorthwest24Regular style={{width: 17, height: 17}} />},
    {id: 'anchors', label: 'Anchors', icon: <AnchorIcon className="w-4 h-4" />},
    {id: 'calibrate', label: 'Calibrate', icon: <TargetEdit24Regular style={{width: 17, height: 17}} />},
  ];
  return (
    <div className="mt-3 rounded-full bg-[#2B282E] px-2 py-1.5 grid grid-cols-3 gap-1 text-[10px]">
      {tabs.map((tab) => {
        const isOn = active === tab.id;
        return (
          <button
            key={tab.id}
            type="button"
            onClick={() => onSelect(tab.id)}
            className={`flex flex-col items-center justify-center px-3 py-1 rounded-full cursor-pointer ${
              isOn ? 'bg-[#E8DDF7] text-[#6B2D9E] font-bold' : 'text-[#C8C6CE] hover:text-white'
            }`}
          >
            {tab.icon}
            <span className="mt-0.5">{tab.label}</span>
          </button>
        );
      })}
    </div>
  );
}
