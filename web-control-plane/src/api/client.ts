import type {
  Anchor,
  AuthResponse,
  Building,
  BuildingBundle,
  BundleSnapshot,
  Device,
  Floor,
  GraphValidationReport,
  NavEdge,
  NavNode,
  Point2D,
  SystemStatus,
  TelemetryPoint,
  WallPolygon,
} from '../types/ips';

let memoryAccessToken = '';
let memoryRefreshToken = '';
let refreshPromise: Promise<boolean> | null = null;
let sessionExpiredHandler: (() => void) | null = null;

export function setAuthTokens(access: string, refresh: string) {
  memoryAccessToken = access;
  memoryRefreshToken = refresh;
}

export function clearAuthTokens() {
  memoryAccessToken = '';
  memoryRefreshToken = '';
}

export function getAccessToken(): string {
  return memoryAccessToken;
}

export function setOnSessionExpired(handler: (() => void) | null) {
  sessionExpiredHandler = handler;
}

export async function refreshSessionTokens(): Promise<boolean> {
  if (!memoryRefreshToken) return false;
  if (refreshPromise) return refreshPromise;
  refreshPromise = (async () => {
    try {
      const res = await fetch('/api/v1/auth/refresh', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({refreshToken: memoryRefreshToken}),
      });
      if (!res.ok) return false;
      const data = (await res.json()) as AuthResponse;
      setAuthTokens(data.accessToken, data.refreshToken);
      return true;
    } catch {
      return false;
    } finally {
      refreshPromise = null;
    }
  })();
  return refreshPromise;
}

function handleExpiredAuthIfNeeded(path: string) {
  if (path.startsWith('/api/v1/auth/')) return;
  clearAuthTokens();
  sessionExpiredHandler?.();
}

async function apiFetch<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const headers = new Headers(init.headers ?? {});
  if (memoryAccessToken) {
    headers.set('Authorization', `Bearer ${memoryAccessToken}`);
  }
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const res = await fetch(path, {...init, headers});
  if (res.status === 401 && retry && !path.startsWith('/api/v1/auth/')) {
    if (memoryRefreshToken && (await refreshSessionTokens())) {
      return apiFetch<T>(path, init, false);
    }
    handleExpiredAuthIfNeeded(path);
  }
  if (!res.ok) {
    let msg = `Request failed (${res.status})`;
    try {
      const errBody = (await res.json()) as {error?: string};
      if (errBody.error) msg = errBody.error;
    } catch {
      // ignore
    }
    throw new Error(msg);
  }
  return (await res.json()) as T;
}

export const ipsApi = {
  getHealth: () =>
    apiFetch<{status: string; dbDialect: string; rustfsBucket: string; activeWsClients: number; telemetryUplinks: number}>(
      '/api/v1/health',
    ),
  getBootstrapStatus: () => apiFetch<{requiresBootstrap: boolean}>('/api/v1/auth/bootstrap-status'),
  login: async (email: string, password: string): Promise<AuthResponse> => {
    const data = await apiFetch<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({email, password}),
    });
    setAuthTokens(data.accessToken, data.refreshToken);
    return data;
  },
  register: async (fullName: string, email: string, password: string): Promise<AuthResponse> => {
    const data = await apiFetch<AuthResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({fullName, email, password}),
    });
    setAuthTokens(data.accessToken, data.refreshToken);
    return data;
  },
  logout: async () => {
    try {
      if (memoryRefreshToken) {
        await fetch('/api/v1/auth/logout', {
          method: 'POST',
          headers: {'Content-Type': 'application/json'},
          body: JSON.stringify({refreshToken: memoryRefreshToken}),
        });
      }
    } finally {
      clearAuthTokens();
    }
  },
  listBuildings: () => apiFetch<Building[]>('/api/v1/buildings'),
  createBuilding: (payload: {name: string; code: string; originLat: number; originLng: number; rotationDeg?: number}) =>
    apiFetch<Building>('/api/v1/buildings', {method: 'POST', body: JSON.stringify(payload)}),
  updateBuilding: (buildingId: string, payload: {name: string; code: string; originLat: number; originLng: number; rotationDeg?: number}) =>
    apiFetch<{id: string}>(`/api/v1/buildings/${buildingId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  createFloor: (
    buildingId: string,
    payload: {levelCode: string; name: string; elevationM: number; heightM: number; baselinePressureHpa?: number},
  ) =>
    apiFetch<Floor>(`/api/v1/buildings/${buildingId}/floors`, {method: 'POST', body: JSON.stringify(payload)}),
  updateFloor: (
    buildingId: string,
    floorId: string,
    payload: {levelCode: string; name: string; elevationM: number; heightM: number; baselinePressureHpa: number},
  ) =>
    apiFetch<{id: string}>(`/api/v1/buildings/${buildingId}/floors/${floorId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  deleteFloor: (buildingId: string, floorId: string) =>
    apiFetch<{deleted: string}>(`/api/v1/buildings/${buildingId}/floors/${floorId}`, {method: 'DELETE'}),
  getBundle: (buildingId = 'bldg-hq-block-b') =>
    apiFetch<BuildingBundle>(`/api/v1/buildings/${buildingId}/bundle`),
  publishBundle: (buildingId = 'bldg-hq-block-b') =>
    apiFetch<{snapshot: BundleSnapshot; bundle: BuildingBundle}>(
      `/api/v1/buildings/${buildingId}/bundle`,
      {method: 'POST'},
    ),
  listSnapshots: (buildingId = 'bldg-hq-block-b') =>
    apiFetch<BundleSnapshot[]>(`/api/v1/buildings/${buildingId}/snapshots`),
  validateGraph: (buildingId = 'bldg-hq-block-b') =>
    apiFetch<GraphValidationReport>(`/api/v1/buildings/${buildingId}/validate-graph`, {
      method: 'POST',
    }),
  updateHelmert: (
    buildingId: string,
    floorId: string,
    payload: {
      refP1PxX: number;
      refP1PxY: number;
      refP1WorldX: number;
      refP1WorldY: number;
      refP2PxX: number;
      refP2PxY: number;
      refP2WorldX: number;
      refP2WorldY: number;
      helmertAccuracyM?: number;
    },
  ) =>
    apiFetch<{
      floorId: string;
      helmertScale: number;
      helmertRotationDeg: number;
      helmertTx: number;
      helmertTy: number;
      helmertAccuracyM: number;
    }>(
      `/api/v1/buildings/${buildingId}/floors/${floorId}/helmert`,
      {method: 'PUT', body: JSON.stringify(payload)},
    ),
  uploadCad: (buildingId: string, floorId: string, file: File, extractWalls = false) => {
    const fd = new FormData();
    fd.append('file', file);
    if (extractWalls) fd.append('extractWalls', 'true');
    return apiFetch<{
      floorId: string;
      cadAssetKey: string;
      cadAssetUrl: string;
      mimeType: string;
      cadWidthPx: number;
      cadHeightPx: number;
      extractedWallCount: number;
    }>(
      `/api/v1/buildings/${buildingId}/floors/${floorId}/cad`,
      {method: 'POST', body: fd},
    );
  },
  extractFloorWalls: (buildingId: string, floorId: string, payload: {replaceExisting?: boolean; wallThicknessM?: number}) =>
    apiFetch<{floorId: string; createdCount: number; replaceExisting: boolean}>(
      `/api/v1/buildings/${buildingId}/floors/${floorId}/extract-walls`,
      {method: 'POST', body: JSON.stringify(payload)},
    ),
  createWall: (floorId: string, payload: {label: string; points: {x: number; y: number}[]; bufferM?: number; strictAvoidance?: boolean}) =>
    apiFetch<WallPolygon>(`/api/v1/floors/${floorId}/walls`, {method: 'POST', body: JSON.stringify(payload)}),
  updateWall: (wallId: string, payload: {label: string; points?: Point2D[]; bufferM?: number; strictAvoidance?: boolean}) =>
    apiFetch<{id: string}>(`/api/v1/walls/${wallId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  deleteWall: (wallId: string) =>
    apiFetch<{deleted: string}>(`/api/v1/walls/${wallId}`, {method: 'DELETE'}),
  createNode: (
    floorId: string,
    payload: {
      code?: string;
      label?: string;
      nodeType?: string;
      xM: number;
      yM: number;
      baseCost?: number;
      connectorGroup?: string;
      connectToNodeId?: string;
      buildingId?: string;
    },
  ) =>
    apiFetch<{node: NavNode; edge?: NavEdge}>(`/api/v1/floors/${floorId}/nodes`, {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  updateNode: (
    nodeId: string,
    payload: {code: string; label: string; nodeType: string; xM: number; yM: number; baseCost: number; connectorGroup?: string},
  ) =>
    apiFetch<{id: string}>(`/api/v1/nodes/${nodeId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  deleteNode: (nodeId: string) =>
    apiFetch<{deleted: string}>(`/api/v1/nodes/${nodeId}`, {method: 'DELETE'}),
  createEdge: (
    buildingId: string,
    payload: {fromNodeId: string; toNodeId: string; edgeType?: string; costWeight?: number; bidirectional?: boolean},
  ) =>
    apiFetch<NavEdge>(`/api/v1/buildings/${buildingId}/edges`, {method: 'POST', body: JSON.stringify(payload)}),
  updateEdge: (edgeId: string, payload: {edgeType: 'walkway' | 'stairs' | 'elevator'; costWeight: number; bidirectional: boolean}) =>
    apiFetch<{id: string}>(`/api/v1/edges/${edgeId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  deleteEdge: (edgeId: string) =>
    apiFetch<{deleted: string}>(`/api/v1/edges/${edgeId}`, {method: 'DELETE'}),
  createAnchor: (
    floorId: string,
    payload: {code?: string; label?: string; anchorType: 'qr' | 'wifi'; bssid?: string; txPowerDbm?: number; xM: number; yM: number; headingDeg?: number},
  ) =>
    apiFetch<Anchor>(`/api/v1/floors/${floorId}/anchors`, {method: 'POST', body: JSON.stringify(payload)}),
  updateAnchor: (
    anchorId: string,
    payload: {
      code: string;
      label: string;
      anchorType?: 'qr' | 'wifi';
      bssid?: string;
      txPowerDbm?: number;
      xM: number;
      yM: number;
      headingDeg: number;
    },
  ) =>
    apiFetch<{id: string}>(`/api/v1/anchors/${anchorId}`, {method: 'PUT', body: JSON.stringify(payload)}),
  deleteAnchor: (anchorId: string) =>
    apiFetch<{deleted: string}>(`/api/v1/anchors/${anchorId}`, {method: 'DELETE'}),
  listDevices: () => apiFetch<Device[]>('/api/v1/fleet/devices'),
  deviceTelemetry: (deviceCode: string) =>
    apiFetch<TelemetryPoint[]>(`/api/v1/fleet/devices/${encodeURIComponent(deviceCode)}/telemetry`),
  sendTelemetryUplink: (payload: {
    deviceCode: string;
    floorCode: string;
    mode: string;
    xM: number;
    yM: number;
    headingDeg: number;
    accuracyM: number;
    particleConfidence: number;
    weinbergK: number;
    stepLengthM: number;
    baroHpa: number;
    imuAccelRms: number;
    wifiApCount: number;
    gnssState: string;
    batteryPct: number;
    qrRelockCode?: string;
    wifiRssi?: Record<string, number>;
    particles?: Point2D[];
  }) =>
    apiFetch<Device>('/api/v1/fleet/telemetry', {method: 'POST', body: JSON.stringify({type: 'telemetry_uplink', ...payload})}),
  getSystemStatus: () => apiFetch<SystemStatus>('/api/v1/system/status'),
  downloadFleetCsv: async () => {
    const doFetch = () =>
      fetch('/api/v1/fleet/export.csv', {
        headers: memoryAccessToken ? {Authorization: `Bearer ${memoryAccessToken}`} : {},
      });
    let res = await doFetch();
    if (res.status === 401) {
      if (memoryRefreshToken && (await refreshSessionTokens())) {
        res = await doFetch();
      } else {
        handleExpiredAuthIfNeeded('/api/v1/fleet/export.csv');
      }
    }
    if (!res.ok) {
      let msg = `Failed to export CSV (${res.status})`;
      try {
        const body = (await res.json()) as {error?: string};
        if (body.error) msg = body.error;
      } catch {
        // ignore
      }
      throw new Error(msg);
    }
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'inertia-ips-fleet-telemetry.csv';
    a.click();
    URL.revokeObjectURL(url);
  },
};
