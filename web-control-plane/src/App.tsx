import {useCallback, useEffect, useRef, useState} from 'react';
import {FluentProvider, Spinner} from '@fluentui/react-components';
import {getAccessToken, ipsApi, refreshSessionTokens, setOnSessionExpired} from './api/client';
import {AuthGateModal} from './components/AuthGateModal';
import {NavRail, type NavTab} from './components/NavRail';
import {SystemStatusModal} from './components/SystemStatusModal';
import {AnchorsWifiPage} from './pages/AnchorsWifiPage';
import {BundleExportPage} from './pages/BundleExportPage';
import {LiveFleetPage} from './pages/LiveFleetPage';
import {MapStudioPage} from './pages/MapStudioPage';
import {FLUENT_SURFACES, fluentPurpleTheme} from './theme/fluentPurpleTheme';
import type {Building, BuildingBundle, Device, FleetKPI, TelemetryTickMessage, User} from './types/ips';

const INITIAL_KPI: FleetKPI = {
  activeUnits: 0,
  totalUnits: 0,
  idleUnits: 0,
  avgParticleConfidence: 0,
  qrWifiRelocks1h: 0,
  meanDriftErrorM: 0,
};

export function App() {
  const [activeTab, setActiveTab] = useState<NavTab>('map-studio');
  const [user, setUser] = useState<User | null>(null);
  const [requiresBootstrap, setRequiresBootstrap] = useState(false);
  const [authModalOpen, setAuthModalOpen] = useState(false);
  const [systemStatusOpen, setSystemStatusOpen] = useState(false);
  const [buildings, setBuildings] = useState<Building[]>([]);
  const [activeBuildingId, setActiveBuildingId] = useState<string>('bldg-hq-block-b');
  const [bundle, setBundle] = useState<BuildingBundle | null>(null);
  const [devices, setDevices] = useState<Device[]>([]);
  const [kpi, setKpi] = useState<FleetKPI>(INITIAL_KPI);
  const [wsConnected, setWsConnected] = useState(false);
  const [bootError, setBootError] = useState('');
  const wsRef = useRef<WebSocket | null>(null);

  const loadBundle = useCallback(
    async (buildingIdOverride?: string) => {
      const targetId = buildingIdOverride || activeBuildingId;
      const [bList, b] = await Promise.all([ipsApi.listBuildings(), ipsApi.getBundle(targetId)]);
      setBuildings(bList);
      setBundle(b);
      if (buildingIdOverride) {
        setActiveBuildingId(buildingIdOverride);
      }
    },
    [activeBuildingId],
  );

  const handleSelectBuilding = useCallback(
    async (buildingId: string) => {
      await loadBundle(buildingId);
    },
    [loadBundle],
  );

  const loadFleetSnapshot = useCallback(async () => {
    try {
      const list = await ipsApi.listDevices();
      setDevices(list);
      const active = list.filter((d) => d.status === 'transmitting');
      const avgConf =
        active.length > 0
          ? active.reduce((acc, d) => acc + d.particleConfidence, 0) / active.length
          : 0;
      const avgErr =
        active.length > 0 ? active.reduce((acc, d) => acc + d.accuracyM, 0) / active.length : 0;
      setKpi((prev) => ({
        activeUnits: active.length,
        totalUnits: list.length,
        idleUnits: list.length - active.length,
        avgParticleConfidence: Number(avgConf.toFixed(1)),
        qrWifiRelocks1h: prev.qrWifiRelocks1h,
        meanDriftErrorM: Number(avgErr.toFixed(2)),
      }));
    } catch {
      // ignore when unauthenticated
    }
  }, []);

  useEffect(() => {
    let active = true;
    (async () => {
      try {
        const status = await ipsApi.getBootstrapStatus();
        if (!active) return;
        setRequiresBootstrap(status.requiresBootstrap);
        setAuthModalOpen(true);
      } catch (err) {
        if (!active) return;
        setBootError(err instanceof Error ? err.message : 'Unable to connect to Inertia IPS Go API');
        setAuthModalOpen(true);
      }
    })();
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    setOnSessionExpired(() => {
      wsRef.current?.close();
      wsRef.current = null;
      setUser(null);
      setBuildings([]);
      setBundle(null);
      setDevices([]);
      setKpi(INITIAL_KPI);
      setWsConnected(false);
      setBootError('Session expired or backend restarted. Please sign in again.');
      setAuthModalOpen(true);
    });
    return () => setOnSessionExpired(null);
  }, []);

  useEffect(() => {
    if (!user) {
      setWsConnected(false);
      return;
    }

    let disposed = false;
    let attempt = 0;
    let retryTimer: number | undefined;

    const connect = async () => {
      if (disposed) return;
      if (attempt > 0) {
        await refreshSessionTokens();
        if (disposed) return;
      }
      const token = getAccessToken();
      if (!token) {
        setWsConnected(false);
        return;
      }

      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const wsUrl = `${proto}//${window.location.host}/ws/telemetry?token=${encodeURIComponent(token)}`;
      const ws = new WebSocket(wsUrl);
      wsRef.current = ws;

      ws.onopen = () => {
        if (disposed) {
          ws.close();
          return;
        }
        const wasReconnect = attempt > 0;
        attempt = 0;
        setWsConnected(true);
        if (wasReconnect) {
          void loadFleetSnapshot();
        }
      };

      ws.onerror = () => {
        setWsConnected(false);
      };

      ws.onclose = () => {
        setWsConnected(false);
        wsRef.current = null;
        if (disposed) return;
        const delayMs = Math.min(15000, 1000 * Math.pow(2, attempt));
        attempt = Math.min(attempt + 1, 5);
        retryTimer = window.setTimeout(() => {
          void connect();
        }, delayMs);
      };

      ws.onmessage = (evt) => {
        try {
          const msg = JSON.parse(evt.data) as TelemetryTickMessage;
          if (msg.type === 'fleet_tick') {
            setDevices(msg.devices);
            setKpi(msg.kpi);
          }
        } catch {
          // ignore malformed telemetry frames
        }
      };
    };

    void connect();

    return () => {
      disposed = true;
      if (retryTimer !== undefined) {
        window.clearTimeout(retryTimer);
      }
      wsRef.current?.close();
      wsRef.current = null;
    };
  }, [user, loadFleetSnapshot]);

  const handleAuthenticated = async (authedUser: User) => {
    setUser(authedUser);
    setRequiresBootstrap(false);
    setAuthModalOpen(false);
    setBootError('');
    await Promise.all([loadBundle(activeBuildingId), loadFleetSnapshot()]);
  };

  const handleLogout = async () => {
    await ipsApi.logout();
    setUser(null);
    setBuildings([]);
    setBundle(null);
    setDevices([]);
    setKpi(INITIAL_KPI);
    setAuthModalOpen(true);
  };

  const canEdit = Boolean(user && (user.role === 'admin' || user.role === 'operator'));

  return (
    <FluentProvider theme={fluentPurpleTheme} style={{height: '100vh', width: '100vw', overflow: 'hidden'}}>
      <div
        className="flex h-screen w-screen overflow-hidden text-[#242424]"
        style={{background: FLUENT_SURFACES.micaCanvas}}
      >
        <NavRail
          activeTab={activeTab}
          onSelectTab={setActiveTab}
          user={user}
          onOpenAuth={() => setAuthModalOpen(true)}
          onOpenSystemStatus={() => setSystemStatusOpen(true)}
        />

        <main className="flex-1 flex flex-col min-w-0 h-full overflow-hidden">
          {!bundle ? (
            <div className="flex-1 flex flex-col items-center justify-center gap-3 text-[#616161]">
              <Spinner size="large" />
              <div className="text-sm font-medium">
                {bootError
                  ? bootError
                  : user
                    ? 'Loading Inertia IPS spatial bundle...'
                    : 'Sign in or register an account to access the Inertia IPS Control Plane.'}
              </div>
            </div>
          ) : activeTab === 'map-studio' ? (
            <MapStudioPage
              bundle={bundle}
              buildings={buildings}
              canEdit={canEdit}
              onSelectBuilding={handleSelectBuilding}
              onRefreshBundle={loadBundle}
            />
          ) : activeTab === 'live-fleet' ? (
            <LiveFleetPage bundle={bundle} devices={devices} kpi={kpi} wsConnected={wsConnected} />
          ) : activeTab === 'anchors' ? (
            <AnchorsWifiPage bundle={bundle} canEdit={canEdit} onRefreshBundle={() => loadBundle()} />
          ) : (
            <BundleExportPage bundle={bundle} canEdit={canEdit} onRefreshBundle={() => loadBundle()} />
          )}
        </main>
      </div>

      <AuthGateModal
        open={authModalOpen}
        blocking={!user}
        requiresBootstrap={requiresBootstrap}
        currentUser={user}
        onAuthenticated={handleAuthenticated}
        onLogout={handleLogout}
        onClose={() => setAuthModalOpen(false)}
      />

      <SystemStatusModal open={systemStatusOpen} user={user} onClose={() => setSystemStatusOpen(false)} />
    </FluentProvider>
  );
}

export default App;
