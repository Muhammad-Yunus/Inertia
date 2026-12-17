import {useEffect, useMemo, useState} from 'react';
import {
  Avatar,
  Badge,
  Button,
  MessageBar,
  MessageBarActions,
  MessageBarBody,
  PresenceBadge,
  Tab,
  TabList,
  Table,
  TableBody,
  TableCell,
  TableHeader,
  TableHeaderCell,
  TableRow,
  ToggleButton,
  Toolbar,
  tokens,
} from '@fluentui/react-components';
import {ArrowDownload24Regular, Cube24Regular, Dismiss24Regular, Layer24Regular, Map24Regular, Pin24Regular, Share24Regular} from '@fluentui/react-icons';
import {ipsApi} from '../api/client';
import {Floor3DExtruder} from '../components/Floor3DExtruder';
import {FloorMapCanvas} from '../components/FloorMapCanvas';
import {FLUENT_SURFACES, IPS_TOKENS} from '../theme/fluentPurpleTheme';
import type {BuildingBundle, Device, FleetKPI, TelemetryPoint} from '../types/ips';

interface LiveFleetPageProps {
  bundle: BuildingBundle;
  devices: Device[];
  kpi: FleetKPI;
  wsConnected: boolean;
}

function compassDir(deg: number): string {
  const dirs = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'];
  return dirs[Math.round((((deg % 360) + 360) % 360) / 45) % 8];
}

export function LiveFleetPage({bundle, devices, kpi, wsConnected}: LiveFleetPageProps) {
  const floorTabs = useMemo(
    () => ['All', ...bundle.floors.map((f) => f.levelCode)],
    [bundle.floors],
  );
  const [floorFilter, setFloorFilter] = useState<string>(bundle.floors[bundle.floors.length - 1]?.levelCode || 'All');
  const [selectedDeviceCode, setSelectedDeviceCode] = useState<string>('');
  const [history, setHistory] = useState<TelemetryPoint[]>([]);
  const [view3D, setView3D] = useState(false);
  const [csvError, setCsvError] = useState('');
  const [layers, setLayers] = useState({walls: true, graph: true, anchors: true, map: true});

  useEffect(() => {
    if (floorFilter !== 'All' && !bundle.floors.some((f) => f.levelCode === floorFilter)) {
      setFloorFilter(bundle.floors[bundle.floors.length - 1]?.levelCode || 'All');
    }
  }, [bundle.building.id, bundle.floors, floorFilter]);

  const filteredDevices = useMemo(() => {
    return devices
      .filter((d) => floorFilter === 'All' || d.floorCode === floorFilter)
      .sort((a, b) => {
        if (a.status !== b.status) return a.status === 'transmitting' ? -1 : 1;
        return a.deviceCode.localeCompare(b.deviceCode);
      });
  }, [devices, floorFilter]);

  const activeDevices = useMemo(
    () => filteredDevices.filter((d) => d.status === 'transmitting'),
    [filteredDevices],
  );

  const selectedDevice = useMemo(
    () =>
      filteredDevices.find((d) => d.deviceCode === selectedDeviceCode) ||
      activeDevices[0] ||
      filteredDevices[0] ||
      devices[0],
    [devices, filteredDevices, activeDevices, selectedDeviceCode],
  );

  const displayFloorCode =
    floorFilter === 'All'
      ? selectedDevice?.floorCode || bundle.floors[bundle.floors.length - 1]?.levelCode || 'GF'
      : floorFilter;
  const activeFloor = useMemo(
    () => bundle.floors.find((f) => f.levelCode === displayFloorCode) || bundle.floors[bundle.floors.length - 1] || null,
    [bundle.floors, displayFloorCode],
  );

  useEffect(() => {
    const devCode = selectedDevice?.deviceCode;
    if (!devCode) {
      setHistory([]);
      return;
    }
    setHistory([]);
    let cancelled = false;
    const load = async () => {
      try {
        const pts = await ipsApi.deviceTelemetry(devCode);
        if (!cancelled) setHistory(pts);
      } catch {
        // ignore
      }
    };
    load();
    const t = setInterval(load, 2000);
    return () => {
      cancelled = true;
      clearInterval(t);
    };
  }, [selectedDevice?.deviceCode]);

  const imuBarsPath = useMemo(() => {
    const pts = history.slice(-18);
    if (pts.length === 0) return '';
    if (pts.length === 1) {
      const y = Math.max(4, Math.min(28, 30 - pts[0].imuAccelRms * 11));
      return `M 0 ${y.toFixed(1)} L 160 ${y.toFixed(1)}`;
    }
    const step = 160 / pts.length;
    return pts.map((p, i) => {
      const x = i * step;
      const y = Math.max(4, Math.min(28, 30 - p.imuAccelRms * 11));
      return `${i === 0 ? 'M' : 'L'} ${x.toFixed(1)} ${y.toFixed(1)} L ${(x + step * 0.8).toFixed(1)} ${y.toFixed(1)}`;
    }).join(' ');
  }, [history]);

  const gyroWavePath = useMemo(() => {
    const pts = history.slice(-18);
    if (pts.length === 0) return '';
    if (pts.length === 1) {
      const y = 16 + Math.sin((pts[0].headingDeg * Math.PI) / 180) * 10;
      return `M 0 ${y.toFixed(1)} L 160 ${y.toFixed(1)}`;
    }
    return pts.map((p, i) => {
      const x = (i / (pts.length - 1)) * 160;
      const y = 16 + Math.sin((p.headingDeg * Math.PI) / 180) * 10;
      return `${i === 0 ? 'M' : 'L'} ${x.toFixed(1)} ${y.toFixed(1)}`;
    }).join(' ');
  }, [history]);

  const confPath = useMemo(() => {
    const pts = history.slice(-18);
    if (pts.length === 0) return '';
    if (pts.length === 1) {
      const y = Math.max(4, Math.min(28, 32 - ((pts[0].confidence - 82) / 18) * 24));
      return `M 0 ${y.toFixed(1)} L 160 ${y.toFixed(1)}`;
    }
    return pts.map((p, i) => {
      const x = (i / (pts.length - 1)) * 160;
      const y = Math.max(4, Math.min(28, 32 - ((p.confidence - 82) / 18) * 24));
      return `${i === 0 ? 'M' : 'L'} ${x.toFixed(1)} ${y.toFixed(1)}`;
    }).join(' ');
  }, [history]);

  const latestRssi = useMemo(() => {
    const last = history[history.length - 1]?.wifiRssi;
    if (!last) return [] as number[];
    return Object.values(last).slice(0, 3);
  }, [history]);

  return (
    <div className="flex flex-col h-full">
      <header
        className="h-[60px] shrink-0 px-4 flex items-center justify-between gap-3"
        style={FLUENT_SURFACES.acrylicHeader}
      >
        <div className="flex items-center gap-3">
          <div className="flex items-center gap-1.5 text-[14px] whitespace-nowrap">
            <span style={{color: tokens.colorNeutralForeground3}}>{bundle.building.name}</span>
            <span style={{color: tokens.colorNeutralForeground4}} aria-hidden="true">›</span>
            <span className="font-semibold" style={{color: tokens.colorNeutralForeground1}}>Live Fleet</span>
          </div>

          <TabList
            size="small"
            selectedValue={floorFilter}
            onTabSelect={(_, d) => setFloorFilter(String(d.value))}
          >
            {floorTabs.map((fl) => (
              <Tab key={fl} value={fl}>
                {fl}
              </Tab>
            ))}
          </TabList>

          <Badge
            appearance="tint"
            color={wsConnected ? 'success' : 'danger'}
            shape="rounded"
            size="large"
            icon={<PresenceBadge status={wsConnected ? 'available' : 'offline'} size="extra-small" />}
          >
            {wsConnected ? 'WS Connected • 500ms' : 'WS Reconnecting...'}
          </Badge>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <Button size="medium" shape="rounded" appearance={view3D ? 'primary' : 'outline'} icon={<Cube24Regular />} onClick={() => setView3D((v) => !v)}>
            {view3D ? '2D Floor' : '3D Fleet'}
          </Button>
          <Button
            size="medium"
            shape="rounded"
            appearance="outline"
            icon={<ArrowDownload24Regular />}
            onClick={async () => {
              setCsvError('');
              try {
                await ipsApi.downloadFleetCsv();
              } catch (err) {
                setCsvError(err instanceof Error ? err.message : 'Failed to export telemetry CSV');
              }
            }}
          >
            Export CSV
          </Button>
        </div>
      </header>

      {csvError && (
        <div className="px-3.5 pt-3 shrink-0">
          <MessageBar intent="error" shape="rounded">
            <MessageBarBody>{csvError}</MessageBarBody>
            <MessageBarActions
              containerAction={
                <Button
                  appearance="transparent"
                  size="small"
                  icon={<Dismiss24Regular />}
                  aria-label="Dismiss CSV error"
                  onClick={() => setCsvError('')}
                />
              }
            />
          </MessageBar>
        </div>
      )}

      <div className="flex-1 min-h-0 p-3.5 flex flex-col gap-3.5 overflow-hidden">
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-3.5 shrink-0">
          {[
            {title: 'Active Mobile Units', value: `${kpi.activeUnits} / ${kpi.totalUnits}`, sub: `${kpi.activeUnits} transmitting, ${kpi.idleUnits} idle`},
            {title: 'Avg Particle Confidence', value: `${kpi.avgParticleConfidence.toFixed(1)}%`, sub: 'Particle Filter converged'},
            {title: 'QR/Wi-Fi Re-locks (1h)', value: `${kpi.qrWifiRelocks1h}`, sub: 'Zero-drift anchor resets'},
            {title: 'Mean Drift Error', value: `${kpi.meanDriftErrorM.toFixed(2)} m`, sub: 'Target < 1.5m, optimal'},
          ].map((card) => (
            <div key={card.title} className="px-4 py-3.5" style={FLUENT_SURFACES.elevatedCard}>
              <div className="text-xs font-medium" style={{color: tokens.colorNeutralForeground2}}>{card.title}</div>
              <div className="text-[26px] font-bold leading-tight mt-1 tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                {card.value}
              </div>
              <div className="text-[11px] mt-0.5" style={{color: tokens.colorNeutralForeground3}}>{card.sub}</div>
            </div>
          ))}
        </div>

        <div className="flex-1 min-h-0 grid grid-cols-1 lg:grid-cols-12 gap-3.5">
          <div className="lg:col-span-8 flex flex-col overflow-hidden min-h-0" style={FLUENT_SURFACES.elevatedCard}>
            <div
              className="px-4 py-3 flex items-center justify-between"
              style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}
            >
              <div>
                <h2 className="text-sm font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                  {displayFloorCode} Floor Plan - Live Mobile Units
                </h2>
                <div className="text-xs" style={{color: tokens.colorNeutralForeground3}}>{activeFloor?.name || 'No floor selected'}</div>
              </div>
              <Badge appearance="tint" color="brand" shape="rounded">
                {activeDevices.length} active on {floorFilter === 'All' ? 'all floors' : floorFilter}
              </Badge>
            </div>

            <div className="relative flex-1 min-h-0 p-2" style={{backgroundColor: tokens.colorNeutralBackground2}}>
              {view3D ? (
                <Floor3DExtruder
                  floors={bundle.floors}
                  walls={bundle.walls}
                  nodes={bundle.nodes}
                  edges={bundle.edges}
                  anchors={bundle.anchors}
                  devices={devices}
                  activeFloorCode={displayFloorCode}
                  showAllFloors={floorFilter === 'All'}
                  onSelectFloorCode={(c) => setFloorFilter(c)}
                />
              ) : activeFloor ? (
                <>
                  <FloorMapCanvas
                    mode="fleet"
                    building={bundle.building}
                    floor={activeFloor}
                    floors={bundle.floors}
                    walls={bundle.walls}
                    nodes={bundle.nodes}
                    edges={bundle.edges}
                    anchors={bundle.anchors}
                    devices={devices}
                    selectedDeviceCode={selectedDevice?.deviceCode}
                    layers={layers}
                    onSelectDevice={(d) => setSelectedDeviceCode(d.deviceCode)}
                  />
                  <Toolbar
                    size="small"
                    aria-label="Fleet Floor Layers"
                    className="absolute bottom-10 left-4 z-20"
                    style={{
                      ...FLUENT_SURFACES.floatingCapsule,
                      padding: '4px',
                      gap: '3px',
                    }}
                  >
                    {[
                      {key: 'walls' as const, label: 'Walls', icon: <Layer24Regular style={{width: 14, height: 14}} />},
                      {key: 'graph' as const, label: 'Graph', icon: <Share24Regular style={{width: 14, height: 14}} />},
                      {key: 'anchors' as const, label: 'Anchors', icon: <Pin24Regular style={{width: 14, height: 14}} />},
                      {key: 'map' as const, label: 'Map', icon: <Map24Regular style={{width: 14, height: 14}} />},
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
              ) : (
                <div className="h-full flex items-center justify-center text-xs" style={{color: tokens.colorNeutralForeground3}}>
                  No floors provisioned for this building.
                </div>
              )}
            </div>
          </div>

          <div className="lg:col-span-4 flex flex-col gap-3.5 min-h-0">
            <div className="flex flex-col overflow-hidden flex-1 min-h-0" style={FLUENT_SURFACES.elevatedCard}>
              <div className="px-4 py-3" style={{borderBottom: `1px solid ${tokens.colorNeutralStroke2}`}}>
                <h3 className="text-sm font-semibold tabular-nums" style={{color: tokens.colorNeutralForeground1}}>
                  Connected Devices ({kpi.activeUnits} Active)
                </h3>
              </div>
              <div className="flex-1 overflow-y-auto">
                <Table size="small" aria-label="Connected Devices">
                  <TableHeader style={{position: 'sticky', top: 0, backgroundColor: tokens.colorNeutralBackground1, zIndex: 1}}>
                    <TableRow>
                      <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Device</TableHeaderCell>
                      <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Floor</TableHeaderCell>
                      <TableHeaderCell style={{fontWeight: 600, fontSize: 11}}>Heading</TableHeaderCell>
                      <TableHeaderCell style={{fontWeight: 600, fontSize: 11, textAlign: 'right'}}>Accuracy</TableHeaderCell>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {filteredDevices.length === 0 ? (
                      <TableRow>
                        <TableCell colSpan={4} className="py-6 text-center text-xs" style={{color: tokens.colorNeutralForeground3}}>
                          No mobile units registered on {floorFilter === 'All' ? 'any floor' : floorFilter}.
                        </TableCell>
                      </TableRow>
                    ) : (
                      filteredDevices.map((d) => {
                        const selected = d.deviceCode === selectedDevice?.deviceCode;
                        const isLive = d.status === 'transmitting';
                        return (
                          <TableRow
                            key={d.deviceCode}
                            onClick={() => setSelectedDeviceCode(d.deviceCode)}
                            style={{
                              cursor: 'pointer',
                              backgroundColor: selected ? IPS_TOKENS.lavenderSoft : undefined,
                              opacity: isLive ? 1 : 0.72,
                            }}
                          >
                            <TableCell className="py-1.5">
                              <div className="flex items-center gap-2 min-w-0">
                                <Avatar
                                  name={d.displayName}
                                  size={24}
                                  color={isLive ? 'grape' : 'neutral'}
                                  badge={{status: isLive ? 'available' : 'offline'}}
                                />
                                <div className="min-w-0">
                                  <div className="font-semibold text-xs truncate">{d.displayName}</div>
                                  <div className="text-[10px]" style={{color: tokens.colorNeutralForeground3}}>
                                    {d.mode} · {isLive ? 'Live' : 'Idle'}
                                  </div>
                                </div>
                              </div>
                            </TableCell>
                            <TableCell className="text-xs font-medium">{d.floorCode}</TableCell>
                            <TableCell className="text-xs tabular-nums whitespace-nowrap">
                              {Math.round(d.headingDeg)}° {compassDir(d.headingDeg)}
                            </TableCell>
                            <TableCell className="text-xs font-semibold text-right tabular-nums whitespace-nowrap">
                              {d.accuracyM.toFixed(2)} m
                            </TableCell>
                          </TableRow>
                        );
                      })
                    )}
                  </TableBody>
                </Table>
              </div>
            </div>

            {selectedDevice && (
              <div className="p-4 shrink-0" style={FLUENT_SURFACES.elevatedCard}>
                <h3 className="text-sm font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                  Device Telemetry Inspector
                </h3>
                <div className="mt-1">
                  <div className="text-[13px] font-semibold" style={{color: tokens.colorNeutralForeground1}}>
                    {selectedDevice.displayName}
                  </div>
                  <div className="text-[11px] tabular-nums" style={{color: tokens.colorNeutralForeground3}}>
                    {selectedDevice.hardwareModel} · {selectedDevice.imuHz} Hz IMU · {selectedDevice.batteryPct}% Battery
                  </div>
                </div>
                <div className="grid grid-cols-2 gap-3 mt-3">
                  <div>
                    <div className="flex items-center justify-between text-[11px] font-semibold mb-1" style={{color: tokens.colorNeutralForeground2}}>
                      <span>IMU Accel RMS</span>
                      <span className="tabular-nums font-mono">
                        {(history[history.length - 1]?.imuAccelRms ?? 0).toFixed(2)} m/s²
                      </span>
                    </div>
                    <svg viewBox="0 0 160 32" className="w-full h-9 bg-[#F8F7FD] rounded-lg border border-[#E6E1F6]">
                      <path d={imuBarsPath} fill="none" stroke={IPS_TOKENS.brandPrimary} strokeWidth="1.5" />
                    </svg>
                  </div>
                  <div>
                    <div className="flex items-center justify-between text-[11px] font-semibold mb-1" style={{color: tokens.colorNeutralForeground2}}>
                      <span>Heading Yaw</span>
                      <span className="tabular-nums font-mono">{Math.round(selectedDevice.headingDeg)}° {compassDir(selectedDevice.headingDeg)}</span>
                    </div>
                    <svg viewBox="0 0 160 32" className="w-full h-9 bg-[#F8F7FD] rounded-lg border border-[#E6E1F6]">
                      <line x1="0" y1="16" x2="160" y2="16" stroke="#E2DCF5" strokeWidth="1" />
                      <path d={gyroWavePath} fill="none" stroke={IPS_TOKENS.brandVibrant} strokeWidth="1.6" />
                    </svg>
                  </div>
                  <div>
                    <div className="text-[11px] font-semibold mb-1" style={{color: tokens.colorNeutralForeground2}}>
                      Wi-Fi RSSI (Top 3 APs)
                    </div>
                    <div className="relative h-9 bg-[#F8F7FD] rounded-lg border border-[#E6E1F6] px-1.5 flex items-center justify-between gap-1">
                      {latestRssi.length === 0 ? (
                        <span className="text-[10px]" style={{color: tokens.colorNeutralForeground3}}>No AP samples</span>
                      ) : (
                        latestRssi.map((val, idx) => (
                          <span
                            key={idx}
                            className="px-1.5 py-0.5 rounded-md text-[8.5px] font-semibold text-white tabular-nums"
                            style={{backgroundColor: idx === 0 ? '#6B2D9E' : idx === 1 ? '#8434B5' : '#9855C4'}}
                          >
                            {Math.round(val)} dBm
                          </span>
                        ))
                      )}
                    </div>
                  </div>
                  <div>
                    <div className="text-[11px] font-semibold mb-1" style={{color: tokens.colorNeutralForeground2}}>
                      Particle Confidence
                    </div>
                    <div className="relative h-9 bg-[#F8F7FD] rounded-lg border border-[#E6E1F6] overflow-hidden">
                      <svg viewBox="0 0 160 32" className="w-full h-full">
                        <path d={confPath} fill="none" stroke={IPS_TOKENS.brandVibrant} strokeWidth="1.8" />
                      </svg>
                      <span className="absolute right-1 top-1 px-1.5 py-0.5 rounded-md bg-[#6B2D9E] text-[9px] font-bold text-white tabular-nums">
                        {selectedDevice.particleConfidence.toFixed(1)}%
                      </span>
                    </div>
                  </div>
                </div>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
