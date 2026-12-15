/**
 * PostgreSQL + Drizzle ORM compatible schema mirroring backend-go/migrations/0001_initial.sql.
 * Allows direct zero-rewrite migration from SQLite to PostgreSQL.
 */
import {doublePrecision, integer, pgTable, text} from 'drizzle-orm/pg-core';

export const users = pgTable('inertia_users', {
  id: text('id').primaryKey(),
  email: text('email').notNull().unique(),
  fullName: text('full_name').notNull(),
  passwordHash: text('password_hash').notNull(),
  role: text('role').notNull(),
  avatarUrl: text('avatar_url').default(''),
  createdAt: text('created_at').notNull(),
});

export const refreshTokens = pgTable('inertia_refresh_tokens', {
  id: text('id').primaryKey(),
  userId: text('user_id').notNull().references(() => users.id, {onDelete: 'cascade'}),
  tokenHash: text('token_hash').notNull().unique(),
  expiresAt: text('expires_at').notNull(),
  revoked: integer('revoked').notNull().default(0),
  createdAt: text('created_at').notNull(),
});

export const buildings = pgTable('inertia_buildings', {
  id: text('id').primaryKey(),
  name: text('name').notNull(),
  code: text('code').notNull(),
  originLat: doublePrecision('origin_lat').notNull(),
  originLng: doublePrecision('origin_lng').notNull(),
  rotationDeg: doublePrecision('rotation_deg').notNull().default(0),
  createdAt: text('created_at').notNull(),
  updatedAt: text('updated_at').notNull(),
});

export const floors = pgTable('inertia_floors', {
  id: text('id').primaryKey(),
  buildingId: text('building_id').notNull().references(() => buildings.id, {onDelete: 'cascade'}),
  levelCode: text('level_code').notNull(),
  name: text('name').notNull(),
  elevationM: doublePrecision('elevation_m').notNull().default(0),
  heightM: doublePrecision('height_m').notNull().default(3.6),
  baselinePressureHpa: doublePrecision('baseline_pressure_hpa').notNull().default(1013.25),
  cadAssetKey: text('cad_asset_key').default(''),
  cadMimeType: text('cad_mime_type').default('image/svg+xml'),
  cadWidthPx: integer('cad_width_px').notNull().default(760),
  cadHeightPx: integer('cad_height_px').notNull().default(440),
  helmertScale: doublePrecision('helmert_scale').notNull().default(0.042),
  helmertRotationDeg: doublePrecision('helmert_rotation_deg').notNull().default(12.4),
  helmertTx: doublePrecision('helmert_tx').notNull().default(0),
  helmertTy: doublePrecision('helmert_ty').notNull().default(0),
  helmertAccuracyM: doublePrecision('helmert_accuracy_m').notNull().default(0.18),
  refP1PxX: doublePrecision('ref_p1_px_x').notNull().default(140),
  refP1PxY: doublePrecision('ref_p1_px_y').notNull().default(140),
  refP1WorldX: doublePrecision('ref_p1_world_x').notNull().default(412.66),
  refP1WorldY: doublePrecision('ref_p1_world_y').notNull().default(180.2),
  refP2PxX: doublePrecision('ref_p2_px_x').notNull().default(620),
  refP2PxY: doublePrecision('ref_p2_px_y').notNull().default(320),
  refP2WorldX: doublePrecision('ref_p2_world_x').notNull().default(219.55),
  refP2WorldY: doublePrecision('ref_p2_world_y').notNull().default(183.6),
  updatedAt: text('updated_at').notNull(),
});

export const wallPolygons = pgTable('inertia_wall_polygons', {
  id: text('id').primaryKey(),
  floorId: text('floor_id').notNull().references(() => floors.id, {onDelete: 'cascade'}),
  label: text('label').notNull().default('Wall'),
  pointsJson: text('points_json').notNull(),
  bufferM: doublePrecision('buffer_m').notNull().default(0.4),
  strictAvoidance: integer('strict_avoidance').notNull().default(1),
  updatedAt: text('updated_at').notNull(),
});

export const navNodes = pgTable('inertia_nav_nodes', {
  id: text('id').primaryKey(),
  floorId: text('floor_id').notNull().references(() => floors.id, {onDelete: 'cascade'}),
  code: text('code').notNull(),
  label: text('label').notNull().default(''),
  nodeType: text('node_type').notNull(),
  xM: doublePrecision('x_m').notNull(),
  yM: doublePrecision('y_m').notNull(),
  baseCost: doublePrecision('base_cost').notNull().default(1.0),
  connectorGroup: text('connector_group').default(''),
  updatedAt: text('updated_at').notNull(),
});

export const navEdges = pgTable('inertia_nav_edges', {
  id: text('id').primaryKey(),
  buildingId: text('building_id').notNull().references(() => buildings.id, {onDelete: 'cascade'}),
  fromNodeId: text('from_node_id').notNull().references(() => navNodes.id, {onDelete: 'cascade'}),
  toNodeId: text('to_node_id').notNull().references(() => navNodes.id, {onDelete: 'cascade'}),
  edgeType: text('edge_type').notNull(),
  costWeight: doublePrecision('cost_weight').notNull().default(1.0),
  bidirectional: integer('bidirectional').notNull().default(1),
});

export const anchors = pgTable('inertia_anchors', {
  id: text('id').primaryKey(),
  floorId: text('floor_id').notNull().references(() => floors.id, {onDelete: 'cascade'}),
  code: text('code').notNull(),
  label: text('label').notNull(),
  anchorType: text('anchor_type').notNull(),
  bssid: text('bssid').default(''),
  txPowerDbm: integer('tx_power_dbm').notNull().default(-42),
  xM: doublePrecision('x_m').notNull(),
  yM: doublePrecision('y_m').notNull(),
  headingDeg: doublePrecision('heading_deg').notNull().default(0),
  updatedAt: text('updated_at').notNull(),
});

export const devices = pgTable('inertia_devices', {
  id: text('id').primaryKey(),
  deviceCode: text('device_code').notNull().unique(),
  displayName: text('display_name').notNull(),
  ownerUserId: text('owner_user_id').references(() => users.id, {onDelete: 'set null'}),
  hardwareModel: text('hardware_model').notNull(),
  floorCode: text('floor_code').notNull(),
  mode: text('mode').notNull().default('PDR+PF'),
  xM: doublePrecision('x_m').notNull(),
  yM: doublePrecision('y_m').notNull(),
  headingDeg: doublePrecision('heading_deg').notNull(),
  accuracyM: doublePrecision('accuracy_m').notNull().default(0.85),
  particleConfidence: doublePrecision('particle_confidence').notNull().default(94.2),
  weinbergK: doublePrecision('weinberg_k').notNull().default(0.48),
  stepLengthM: doublePrecision('step_length_m').notNull().default(0.68),
  baroHpa: doublePrecision('baro_hpa').notNull().default(1012.4),
  batteryPct: integer('battery_pct').notNull().default(85),
  imuHz: integer('imu_hz').notNull().default(50),
  wifiApCount: integer('wifi_ap_count').notNull().default(6),
  gnssState: text('gnss_state').notNull().default('Standby'),
  status: text('status').notNull().default('transmitting'),
  lastSeenAt: text('last_seen_at').notNull(),
});

export const telemetryLogs = pgTable('inertia_telemetry_logs', {
  id: text('id').primaryKey(),
  deviceId: text('device_id').notNull().references(() => devices.id, {onDelete: 'cascade'}),
  floorCode: text('floor_code').notNull(),
  xM: doublePrecision('x_m').notNull(),
  yM: doublePrecision('y_m').notNull(),
  headingDeg: doublePrecision('heading_deg').notNull(),
  accuracyM: doublePrecision('accuracy_m').notNull(),
  confidence: doublePrecision('confidence').notNull(),
  imuAccelRms: doublePrecision('imu_accel_rms').notNull(),
  baroHpa: doublePrecision('baro_hpa').notNull(),
  wifiRssiJson: text('wifi_rssi_json').notNull(),
  recordedAt: text('recorded_at').notNull(),
});

export const bundleSnapshots = pgTable('inertia_bundle_snapshots', {
  id: text('id').primaryKey(),
  buildingId: text('building_id').notNull().references(() => buildings.id, {onDelete: 'cascade'}),
  version: integer('version').notNull(),
  storageKey: text('storage_key').notNull(),
  nodeCount: integer('node_count').notNull(),
  edgeCount: integer('edge_count').notNull(),
  wallCount: integer('wall_count').notNull(),
  anchorCount: integer('anchor_count').notNull(),
  createdBy: text('created_by').notNull(),
  createdAt: text('created_at').notNull(),
});
