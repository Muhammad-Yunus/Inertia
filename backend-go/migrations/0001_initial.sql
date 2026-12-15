-- 100% PostgreSQL-compatible schema (also executes cleanly on SQLite 3)
-- Uses inertia_* table prefix so shared Postgres databases never collide with other schemas.

CREATE TABLE IF NOT EXISTS inertia_users (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    full_name TEXT NOT NULL,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('admin', 'operator', 'field_user')),
    avatar_url TEXT DEFAULT '',
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_refresh_tokens (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES inertia_users(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    expires_at TEXT NOT NULL,
    revoked INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_buildings (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    code TEXT NOT NULL,
    origin_lat DOUBLE PRECISION NOT NULL,
    origin_lng DOUBLE PRECISION NOT NULL,
    rotation_deg DOUBLE PRECISION NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_floors (
    id TEXT PRIMARY KEY,
    building_id TEXT NOT NULL REFERENCES inertia_buildings(id) ON DELETE CASCADE,
    level_code TEXT NOT NULL,
    name TEXT NOT NULL,
    elevation_m DOUBLE PRECISION NOT NULL DEFAULT 0,
    height_m DOUBLE PRECISION NOT NULL DEFAULT 3.6,
    baseline_pressure_hpa DOUBLE PRECISION NOT NULL DEFAULT 1013.25,
    cad_asset_key TEXT DEFAULT '',
    cad_mime_type TEXT DEFAULT 'image/svg+xml',
    cad_width_px INTEGER NOT NULL DEFAULT 760,
    cad_height_px INTEGER NOT NULL DEFAULT 440,
    helmert_scale DOUBLE PRECISION NOT NULL DEFAULT 0.042,
    helmert_rotation_deg DOUBLE PRECISION NOT NULL DEFAULT 12.4,
    helmert_tx DOUBLE PRECISION NOT NULL DEFAULT 0,
    helmert_ty DOUBLE PRECISION NOT NULL DEFAULT 0,
    helmert_accuracy_m DOUBLE PRECISION NOT NULL DEFAULT 0.18,
    ref_p1_px_x DOUBLE PRECISION NOT NULL DEFAULT 140,
    ref_p1_px_y DOUBLE PRECISION NOT NULL DEFAULT 140,
    ref_p1_world_x DOUBLE PRECISION NOT NULL DEFAULT 412.66,
    ref_p1_world_y DOUBLE PRECISION NOT NULL DEFAULT 180.20,
    ref_p2_px_x DOUBLE PRECISION NOT NULL DEFAULT 620,
    ref_p2_px_y DOUBLE PRECISION NOT NULL DEFAULT 320,
    ref_p2_world_x DOUBLE PRECISION NOT NULL DEFAULT 219.55,
    ref_p2_world_y DOUBLE PRECISION NOT NULL DEFAULT 183.60,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_wall_polygons (
    id TEXT PRIMARY KEY,
    floor_id TEXT NOT NULL REFERENCES inertia_floors(id) ON DELETE CASCADE,
    label TEXT NOT NULL DEFAULT 'Wall',
    points_json TEXT NOT NULL,
    buffer_m DOUBLE PRECISION NOT NULL DEFAULT 0.4,
    strict_avoidance INTEGER NOT NULL DEFAULT 1,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_nav_nodes (
    id TEXT PRIMARY KEY,
    floor_id TEXT NOT NULL REFERENCES inertia_floors(id) ON DELETE CASCADE,
    code TEXT NOT NULL,
    label TEXT NOT NULL DEFAULT '',
    node_type TEXT NOT NULL CHECK (node_type IN ('corridor', 'room', 'stairs', 'elevator', 'entrance')),
    x_m DOUBLE PRECISION NOT NULL,
    y_m DOUBLE PRECISION NOT NULL,
    base_cost DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    connector_group TEXT DEFAULT '',
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_nav_edges (
    id TEXT PRIMARY KEY,
    building_id TEXT NOT NULL REFERENCES inertia_buildings(id) ON DELETE CASCADE,
    from_node_id TEXT NOT NULL REFERENCES inertia_nav_nodes(id) ON DELETE CASCADE,
    to_node_id TEXT NOT NULL REFERENCES inertia_nav_nodes(id) ON DELETE CASCADE,
    edge_type TEXT NOT NULL CHECK (edge_type IN ('walkway', 'stairs', 'elevator')),
    cost_weight DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    bidirectional INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE IF NOT EXISTS inertia_anchors (
    id TEXT PRIMARY KEY,
    floor_id TEXT NOT NULL REFERENCES inertia_floors(id) ON DELETE CASCADE,
    code TEXT NOT NULL,
    label TEXT NOT NULL,
    anchor_type TEXT NOT NULL CHECK (anchor_type IN ('qr', 'wifi')),
    bssid TEXT DEFAULT '',
    tx_power_dbm INTEGER NOT NULL DEFAULT -42,
    x_m DOUBLE PRECISION NOT NULL,
    y_m DOUBLE PRECISION NOT NULL,
    heading_deg DOUBLE PRECISION NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_devices (
    id TEXT PRIMARY KEY,
    device_code TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    owner_user_id TEXT REFERENCES inertia_users(id) ON DELETE SET NULL,
    hardware_model TEXT NOT NULL,
    floor_code TEXT NOT NULL,
    mode TEXT NOT NULL DEFAULT 'PDR+PF',
    x_m DOUBLE PRECISION NOT NULL,
    y_m DOUBLE PRECISION NOT NULL,
    heading_deg DOUBLE PRECISION NOT NULL,
    accuracy_m DOUBLE PRECISION NOT NULL DEFAULT 0.85,
    particle_confidence DOUBLE PRECISION NOT NULL DEFAULT 94.2,
    weinberg_k DOUBLE PRECISION NOT NULL DEFAULT 0.48,
    step_length_m DOUBLE PRECISION NOT NULL DEFAULT 0.68,
    baro_hpa DOUBLE PRECISION NOT NULL DEFAULT 1012.4,
    battery_pct INTEGER NOT NULL DEFAULT 85,
    imu_hz INTEGER NOT NULL DEFAULT 50,
    wifi_ap_count INTEGER NOT NULL DEFAULT 6,
    gnss_state TEXT NOT NULL DEFAULT 'Standby',
    status TEXT NOT NULL DEFAULT 'transmitting',
    last_seen_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_telemetry_logs (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL REFERENCES inertia_devices(id) ON DELETE CASCADE,
    floor_code TEXT NOT NULL,
    x_m DOUBLE PRECISION NOT NULL,
    y_m DOUBLE PRECISION NOT NULL,
    heading_deg DOUBLE PRECISION NOT NULL,
    accuracy_m DOUBLE PRECISION NOT NULL,
    confidence DOUBLE PRECISION NOT NULL,
    imu_accel_rms DOUBLE PRECISION NOT NULL,
    baro_hpa DOUBLE PRECISION NOT NULL,
    wifi_rssi_json TEXT NOT NULL,
    qr_relock_code TEXT DEFAULT '',
    particles_json TEXT DEFAULT '[]',
    recorded_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inertia_bundle_snapshots (
    id TEXT PRIMARY KEY,
    building_id TEXT NOT NULL REFERENCES inertia_buildings(id) ON DELETE CASCADE,
    version INTEGER NOT NULL,
    storage_key TEXT NOT NULL,
    node_count INTEGER NOT NULL,
    edge_count INTEGER NOT NULL,
    wall_count INTEGER NOT NULL,
    anchor_count INTEGER NOT NULL,
    created_by TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_inertia_floors_building ON inertia_floors(building_id);
CREATE INDEX IF NOT EXISTS idx_inertia_walls_floor ON inertia_wall_polygons(floor_id);
CREATE INDEX IF NOT EXISTS idx_inertia_nodes_floor ON inertia_nav_nodes(floor_id);
CREATE INDEX IF NOT EXISTS idx_inertia_edges_building ON inertia_nav_edges(building_id);
CREATE INDEX IF NOT EXISTS idx_inertia_anchors_floor ON inertia_anchors(floor_id);
CREATE INDEX IF NOT EXISTS idx_inertia_telemetry_device ON inertia_telemetry_logs(device_id, recorded_at);
