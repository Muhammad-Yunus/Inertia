export interface User {
  id: string;
  email: string;
  fullName: string;
  role: 'admin' | 'operator' | 'field_user';
  avatarUrl: string;
  createdAt: string;
}

export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  expiresInSec: number;
  user: User;
}

export interface Building {
  id: string;
  name: string;
  code: string;
  originLat: number;
  originLng: number;
  rotationDeg: number;
  createdAt: string;
  updatedAt: string;
}

export interface Floor {
  id: string;
  buildingId: string;
  levelCode: 'GF' | '1F' | '2F' | string;
  name: string;
  elevationM: number;
  heightM: number;
  baselinePressureHpa: number;
  cadAssetKey: string;
  cadAssetUrl: string;
  cadMimeType: string;
  cadWidthPx: number;
  cadHeightPx: number;
  helmertScale: number;
  helmertRotationDeg: number;
  helmertTx: number;
  helmertTy: number;
  helmertAccuracyM: number;
  refP1PxX: number;
  refP1PxY: number;
  refP1WorldX: number;
  refP1WorldY: number;
  refP2PxX: number;
  refP2PxY: number;
  refP2WorldX: number;
  refP2WorldY: number;
  updatedAt: string;
}

export interface Point2D {
  x: number;
  y: number;
}

export interface WallPolygon {
  id: string;
  floorId: string;
  label: string;
  points: Point2D[];
  bufferM: number;
  strictAvoidance: boolean;
  updatedAt: string;
}

export interface NavNode {
  id: string;
  floorId: string;
  code: string;
  label: string;
  nodeType: 'corridor' | 'room' | 'stairs' | 'elevator' | 'entrance';
  xM: number;
  yM: number;
  baseCost: number;
  connectorGroup: string;
  updatedAt: string;
}

export interface NavEdge {
  id: string;
  buildingId: string;
  fromNodeId: string;
  toNodeId: string;
  edgeType: 'walkway' | 'stairs' | 'elevator';
  costWeight: number;
  bidirectional: boolean;
}

export interface Anchor {
  id: string;
  floorId: string;
  code: string;
  label: string;
  anchorType: 'qr' | 'wifi';
  bssid: string;
  txPowerDbm: number;
  xM: number;
  yM: number;
  headingDeg: number;
  updatedAt: string;
}

export interface BuildingBundle {
  bundleVersion: number;
  generatedAt: string;
  building: Building;
  floors: Floor[];
  walls: WallPolygon[];
  nodes: NavNode[];
  edges: NavEdge[];
  anchors: Anchor[];
  storageKey?: string;
}

export interface BundleSnapshot {
  id: string;
  buildingId: string;
  version: number;
  storageKey: string;
  nodeCount: number;
  edgeCount: number;
  wallCount: number;
  anchorCount: number;
  createdBy: string;
  createdAt: string;
}

export interface GraphValidationReport {
  valid: boolean;
  totalNodes: number;
  totalEdges: number;
  connectedFloors: string[];
  disconnectedNodes: string[];
  wallIntersections: string[];
  verticalConnectors: number;
  message: string;
}

export interface Device {
  id: string;
  deviceCode: string;
  displayName: string;
  ownerUserId: string;
  hardwareModel: string;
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
  batteryPct: number;
  imuHz: number;
  wifiApCount: number;
  gnssState: string;
  status: 'transmitting' | 'idle';
  lastSeenAt: string;
  particles?: Point2D[];
}

export interface TelemetryPoint {
  id: string;
  deviceId: string;
  floorCode: string;
  xM: number;
  yM: number;
  headingDeg: number;
  accuracyM: number;
  confidence: number;
  imuAccelRms: number;
  baroHpa: number;
  wifiRssi: Record<string, number>;
  recordedAt: string;
}

export interface FleetKPI {
  activeUnits: number;
  totalUnits: number;
  idleUnits: number;
  avgParticleConfidence: number;
  qrWifiRelocks1h: number;
  meanDriftErrorM: number;
}

export interface TelemetryTickMessage {
  type: 'fleet_tick';
  timestamp: string;
  kpi: FleetKPI;
  devices: Device[];
}

export interface SystemStatus {
  service: string;
  dbDialect: string;
  dbHost: string;
  dbName: string;
  rustfsEndpoint: string;
  rustfsRegion: string;
  rustfsBucket: string;
  rustfsS3Active: boolean;
  gmapsConfigured: boolean;
  metrics: {
    httpRequests: number;
    http5xx: number;
    authFailures: number;
    telemetryUplinks: number;
    activeWsClients: number;
    avgLatencyMs: number;
    uptimeSec: number;
  };
}
