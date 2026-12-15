package db

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"math"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/models"
	"inertia-ips/backend/internal/storage"

	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
	_ "modernc.org/sqlite"
)

type Store struct {
	DB      *sql.DB
	Dialect string
	DBHost  string
	DBName  string
}

func OpenAndMigrate(dbPath string, migrationSQL string, rustfs *storage.RustFSStore) (*Store, error) {
	dialect := strings.ToLower(strings.TrimSpace(os.Getenv("DB_DIALECT")))
	if dialect == "" {
		dialect = "sqlite"
	}

	var sqlDB *sql.DB
	var dbHost, dbName string

	switch dialect {
	case "postgres", "postgresql":
		dialect = "postgres"
		dsn, host, name, err := buildPostgresDSN()
		if err != nil {
			return nil, err
		}
		dbHost = host
		dbName = name
		sqlDB, err = sql.Open("pgx", dsn)
		if err != nil {
			return nil, err
		}
		sqlDB.SetMaxOpenConns(25)
		sqlDB.SetMaxIdleConns(5)
		sqlDB.SetConnMaxLifetime(30 * time.Minute)
		ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
		defer cancel()
		if err := sqlDB.PingContext(ctx); err != nil {
			return nil, fmt.Errorf("postgres ping failed (%s/%s): %w", host, name, err)
		}
	case "sqlite", "sqlite3":
		dialect = "sqlite"
		absPath, err := filepath.Abs(dbPath)
		if err != nil {
			absPath = dbPath
		}
		if err := os.MkdirAll(filepath.Dir(absPath), 0o750); err != nil {
			return nil, err
		}
		dbHost = "local-file"
		dbName = absPath
		dsn := fmt.Sprintf("file:%s?_pragma=journal_mode(WAL)&_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)", absPath)
		sqlDB, err = sql.Open("sqlite", dsn)
		if err != nil {
			return nil, err
		}
		sqlDB.SetMaxOpenConns(1)
	default:
		return nil, fmt.Errorf("unsupported DB_DIALECT %q (expected sqlite or postgres)", dialect)
	}

	if _, err := sqlDB.Exec(migrationSQL); err != nil {
		return nil, fmt.Errorf("migration failed: %w", err)
	}

	s := &Store{DB: sqlDB, Dialect: dialect, DBHost: dbHost, DBName: dbName}
	s.ensureTelemetryColumns()
	if err := s.seedIfEmpty(rustfs); err != nil {
		return nil, fmt.Errorf("seed failed: %w", err)
	}
	return s, nil
}

func buildPostgresDSN() (string, string, string, error) {
	if rawURL := strings.TrimSpace(os.Getenv("DATABASE_URL")); rawURL != "" {
		u, err := url.Parse(rawURL)
		if err != nil {
			return "", "", "", fmt.Errorf("invalid DATABASE_URL: %w", err)
		}
		return rawURL, u.Hostname(), strings.TrimPrefix(u.Path, "/"), nil
	}
	host := envDefault("DB_HOST", "127.0.0.1")
	port := envDefault("DB_PORT", "5432")
	name := envDefault("DB_NAME", "inertia_ips")
	user := envDefault("DB_USER", "postgres")
	pass := os.Getenv("DB_PASSWORD")
	sslMode := normalizePostgresSSLMode(envDefault("DB_SSLMODE", "disable"))

	query := url.Values{}
	query.Set("sslmode", sslMode)
	query.Set("default_query_exec_mode", "simple_protocol")

	u := &url.URL{
		Scheme:   "postgres",
		User:     url.UserPassword(user, pass),
		Host:     fmt.Sprintf("%s:%s", host, port),
		Path:     "/" + name,
		RawQuery: query.Encode(),
	}
	return u.String(), host, name, nil
}

func normalizePostgresSSLMode(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "true", "1", "yes", "on", "require":
		return "require"
	case "false", "0", "no", "off", "disable":
		return "disable"
	case "allow", "prefer", "verify-ca", "verify-full":
		return strings.ToLower(strings.TrimSpace(raw))
	default:
		return "require"
	}
}

func envDefault(k, d string) string {
	if v := strings.TrimSpace(os.Getenv(k)); v != "" {
		return v
	}
	return d
}

// Rebind converts SQLite/ANSI `?` placeholders into PostgreSQL `$1, $2, ...` when Dialect == "postgres".
func (s *Store) Rebind(query string) string {
	if s.Dialect != "postgres" {
		return query
	}
	var b strings.Builder
	b.Grow(len(query) + 16)
	idx := 1
	inSingle := false
	for i := 0; i < len(query); i++ {
		ch := query[i]
		if ch == '\'' {
			inSingle = !inSingle
			b.WriteByte(ch)
			continue
		}
		if ch == '?' && !inSingle {
			b.WriteByte('$')
			b.WriteString(strconv.Itoa(idx))
			idx++
		} else {
			b.WriteByte(ch)
		}
	}
	return b.String()
}

func (s *Store) Exec(query string, args ...any) (sql.Result, error) {
	return s.DB.Exec(s.Rebind(query), args...)
}

func (s *Store) Query(query string, args ...any) (*sql.Rows, error) {
	return s.DB.Query(s.Rebind(query), args...)
}

func (s *Store) QueryRow(query string, args ...any) *sql.Row {
	return s.DB.QueryRow(s.Rebind(query), args...)
}

func (s *Store) ensureTelemetryColumns() {
	if s.Dialect == "postgres" {
		_, _ = s.DB.Exec(`ALTER TABLE inertia_telemetry_logs ADD COLUMN IF NOT EXISTS qr_relock_code TEXT DEFAULT ''`)
		_, _ = s.DB.Exec(`ALTER TABLE inertia_telemetry_logs ADD COLUMN IF NOT EXISTS particles_json TEXT DEFAULT '[]'`)
		return
	}
	_, _ = s.DB.Exec(`ALTER TABLE inertia_telemetry_logs ADD COLUMN qr_relock_code TEXT DEFAULT ''`)
	_, _ = s.DB.Exec(`ALTER TABLE inertia_telemetry_logs ADD COLUMN particles_json TEXT DEFAULT '[]'`)
}

func (s *Store) seedIfEmpty(rustfs *storage.RustFSStore) error {
	var userCount int
	if err := s.QueryRow(`SELECT COUNT(*) FROM inertia_users`).Scan(&userCount); err != nil {
		return err
	}
	if userCount > 0 {
		return nil
	}

	now := time.Now().UTC().Format(time.RFC3339)

	type seedUser struct {
		id, email, name, pass, role string
	}
	users := []seedUser{
		{"usr-admin-01", "admin@ips.local", "Elena Vance", "Admin123!", "admin"},
		{"usr-oper-01", "operator@ips.local", "Marcus Chen", "Operator123!", "operator"},
		{"usr-yunus-01", "yunus@ips.local", "M. Yunus", "User123!", "field_user"},
	}
	for _, u := range users {
		hash, err := auth.HashPassword(u.pass)
		if err != nil {
			return err
		}
		if _, err := s.Exec(
			`INSERT INTO inertia_users (id, email, full_name, password_hash, role, avatar_url, created_at) VALUES (?, ?, ?, ?, ?, '', ?)`,
			u.id, u.email, u.name, hash, u.role, now,
		); err != nil {
			return err
		}
	}

	bldgID := "bldg-hq-block-b"
	if _, err := s.Exec(
		`INSERT INTO inertia_buildings (id, name, code, origin_lat, origin_lng, rotation_deg, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		bldgID, "Headquarters - Block B", "HQ-B", 37.422065, -122.084089, 12.4, now, now,
	); err != nil {
		return err
	}

	type seedFloor struct {
		id, code, name string
		elev, hpa      float64
		cadKey         string
	}
	floors := []seedFloor{
		{"floor-hq-gf", "GF", "HQ - Block B, Ground Floor", 0.0, 1013.25, "cad/hq-block-b-gf.svg"},
		{"floor-hq-1f", "1F", "HQ - Block B, Level 1", 3.6, 1012.82, "cad/hq-block-b-1f.svg"},
		{"floor-hq-2f", "2F", "HQ - Block B, Level 2", 7.2, 1012.40, "cad/hq-block-b-2f.svg"},
	}
	for _, f := range floors {
		svgBytes := GenerateFloorCADSVG(f.code, f.name)
		_ = rustfs.PutObject(context.Background(), f.cadKey, svgBytes, "image/svg+xml")

		if _, err := s.Exec(`
			INSERT INTO inertia_floors (
				id, building_id, level_code, name, elevation_m, height_m, baseline_pressure_hpa,
				cad_asset_key, cad_mime_type, cad_width_px, cad_height_px,
				helmert_scale, helmert_rotation_deg, helmert_tx, helmert_ty, helmert_accuracy_m,
				ref_p1_px_x, ref_p1_px_y, ref_p1_world_x, ref_p1_world_y,
				ref_p2_px_x, ref_p2_px_y, ref_p2_world_x, ref_p2_world_y,
				updated_at
			) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			f.id, bldgID, f.code, f.name, f.elev, 3.6, f.hpa,
			f.cadKey, "image/svg+xml", 760, 440,
			0.042, 12.4, 0.0, 0.0, 0.18,
			140, 140, 412.66, 180.20,
			620, 320, 219.55, 183.60,
			now,
		); err != nil {
			return err
		}

		if err := s.seedFloorGeometry(f.id, f.code, now); err != nil {
			return err
		}
	}

	verticalLinks := [][4]string{
		{"edge-v-sw-gf-1f", "node-gf-stair-w", "node-1f-stair-w", "stairs"},
		{"edge-v-sw-1f-2f", "node-1f-stair-w", "node-2f-stair-w", "stairs"},
		{"edge-v-se-gf-1f", "node-gf-stair-e", "node-1f-stair-e", "stairs"},
		{"edge-v-se-1f-2f", "node-1f-stair-e", "node-2f-stair-e", "stairs"},
		{"edge-v-el-gf-1f", "node-gf-elev", "node-1f-elev", "elevator"},
		{"edge-v-el-1f-2f", "node-1f-elev", "node-2f-elev", "elevator"},
	}
	for _, vl := range verticalLinks {
		weight := 2.4
		if vl[3] == "elevator" {
			weight = 1.6
		}
		if _, err := s.Exec(
			`INSERT INTO inertia_nav_edges (id, building_id, from_node_id, to_node_id, edge_type, cost_weight, bidirectional) VALUES (?, ?, ?, ?, ?, ?, 1)`,
			vl[0], bldgID, vl[1], vl[2], vl[3], weight,
		); err != nil {
			return err
		}
	}

	type seedDev struct {
		id, code, name, owner, hw, floor, mode string
		x, y, heading, acc, conf               float64
		bat                                    int
		status                                 string
	}
	devices := []seedDev{
		{"dev-04", "DEV-04", "DEV-04 (Yunus)", "usr-yunus-01", "Samsung SM-G991", "2F", "PDR+PF", 34.6, 17.8, 142.4, 0.82, 96.4, 78, "transmitting"},
		{"dev-11", "DEV-11", "DEV-11", "", "Pixel 8 Pro", "2F", "PDR+PF", 52.4, 15.6, 310.0, 1.14, 93.8, 84, "transmitting"},
		{"dev-09", "DEV-09", "DEV-09", "", "Samsung S24", "2F", "PDR+PF", 16.5, 24.4, 88.0, 0.75, 95.9, 91, "transmitting"},
		{"dev-02", "DEV-02", "DEV-02", "", "Pixel 7", "2F", "PDR+PF", 22.8, 30.2, 215.0, 1.20, 91.5, 63, "transmitting"},
		{"dev-14", "DEV-14", "DEV-14", "", "OnePlus 12", "2F", "PDR+PF", 41.2, 29.8, 12.0, 0.92, 94.7, 88, "transmitting"},
		{"dev-05", "DEV-05", "DEV-05", "", "Pixel 8", "1F", "PDR+PF", 20.4, 13.0, 92.0, 0.88, 95.1, 82, "transmitting"},
		{"dev-01", "DEV-01", "DEV-01", "", "Pixel 9", "GF", "PDR+PF", 38.4, 30.2, 0.0, 0.79, 96.2, 95, "transmitting"},
		{"dev-06", "DEV-06", "DEV-06", "", "Zebra TC58", "GF", "Idle", 16.5, 30.2, 0, 1.40, 88.0, 100, "idle"},
	}

	for _, d := range devices {
		baro := 1012.4
		if d.floor == "1F" {
			baro = 1012.82
		} else if d.floor == "GF" {
			baro = 1013.25
		}
		if _, err := s.Exec(`
			INSERT INTO inertia_devices (
				id, device_code, display_name, owner_user_id, hardware_model, floor_code, mode,
				x_m, y_m, heading_deg, accuracy_m, particle_confidence, weinberg_k, step_length_m,
				baro_hpa, battery_pct, imu_hz, wifi_ap_count, gnss_state, status, last_seen_at
			) VALUES (?, ?, ?, NULLIF(?, ''), ?, ?, ?, ?, ?, ?, ?, ?, 0.48, 0.68, ?, ?, 50, 3, 'Standby', ?, ?)`,
			d.id, d.code, d.name, d.owner, d.hw, d.floor, d.mode,
			d.x, d.y, d.heading, d.acc, d.conf, baro, d.bat, d.status, now,
		); err != nil {
			return err
		}

		// Persist initial baseline calibration snapshot from seeded device state (zero random loop)
		if d.status == "transmitting" {
			rssiBytes, _ := json.Marshal(map[string]float64{
				fmt.Sprintf("AP-%s-01", d.floor): -58,
				fmt.Sprintf("AP-%s-02", d.floor): -64,
				fmt.Sprintf("AP-%s-03", d.floor): -71,
			})
			relock := ""
			if d.code == "DEV-04" {
				relock = "QR-02-03"
			}
			_, _ = s.Exec(`
				INSERT INTO inertia_telemetry_logs (
					id, device_id, floor_code, x_m, y_m, heading_deg, accuracy_m, confidence,
					imu_accel_rms, baro_hpa, wifi_rssi_json, qr_relock_code, particles_json, recorded_at
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '[]', ?)`,
				uuid.NewString(), d.id, d.floor, d.x, d.y, d.heading, d.acc, d.conf, 1.35, baro, string(rssiBytes), relock, now,
			)
		}
	}

	return nil
}

func (s *Store) seedFloorGeometry(floorID, levelCode, now string) error {
	prefix := map[string]string{"GF": "gf", "1F": "1f", "2F": "2f"}[levelCode]

	type rectWall struct {
		label          string
		x1, y1, x2, y2 float64
	}
	wallRects := []rectWall{
		{"Outer North-West Wall", 6.0, 4.0, 33.8, 4.6},
		{"Outer North-East Wall", 43.0, 4.0, 70.0, 4.6},
		{"Outer West Wall", 6.0, 4.6, 6.6, 39.4},
		{"Outer East Wall", 69.4, 4.6, 70.0, 39.4},
		{"Outer South-West Wall", 6.0, 39.4, 33.8, 40.0},
		{"Outer South-East Wall", 43.0, 39.4, 70.0, 40.0},
		{"Server Room Partition", 15.2, 4.6, 15.8, 11.4},
		{"Lab B1 Partition", 25.8, 4.6, 26.4, 11.4},
		{"North Core Left Wall", 33.4, 4.6, 34.0, 11.4},
		{"North Core Right Wall", 42.8, 4.6, 43.4, 11.4},
		{"Workshop B4 Partition", 54.6, 4.6, 55.2, 11.4},
		{"West Wing Stair Barrier", 6.6, 18.2, 13.4, 18.8},
		{"East Wing Stair Barrier", 62.6, 18.2, 69.4, 18.8},
		{"Center-Left Elevator Core", 20.0, 15.8, 27.6, 28.0},
		{"Center-Right Shaft Core", 49.0, 15.8, 56.8, 20.8},
		{"South Atrium Left Wall", 33.4, 32.6, 34.0, 39.4},
		{"South Atrium Right Wall", 42.8, 32.6, 43.4, 39.4},
		{"Meeting / Office Divider", 51.6, 32.6, 52.2, 39.4},
	}

	for i, w := range wallRects {
		pts := []models.Point2D{{X: w.x1, Y: w.y1}, {X: w.x2, Y: w.y1}, {X: w.x2, Y: w.y2}, {X: w.x1, Y: w.y2}}
		ptsBytes, _ := json.Marshal(pts)
		if _, err := s.Exec(
			`INSERT INTO inertia_wall_polygons (id, floor_id, label, points_json, buffer_m, strict_avoidance, updated_at) VALUES (?, ?, ?, ?, 0.4, 1, ?)`,
			fmt.Sprintf("wall-%s-%02d", prefix, i+1), floorID, w.label, string(ptsBytes), now,
		); err != nil {
			return err
		}
	}

	type seedNode struct {
		id, code, label, nodeType, conn string
		x, y                            float64
	}
	roomNorthLeft := "Server Room B2"
	if levelCode == "GF" {
		roomNorthLeft = "Security Desk"
	} else if levelCode == "1F" {
		roomNorthLeft = "NOC Operations"
	}

	nodes := []seedNode{
		{fmt.Sprintf("node-%s-nw", prefix), fmt.Sprintf("N-%s1", prefix), "NW Corridor Corner", "corridor", "", 16.5, 13.0},
		{fmt.Sprintf("node-%s-nmid1", prefix), fmt.Sprintf("N-%s2", prefix), "North Lab Spur", "corridor", "", 29.8, 13.0},
		{fmt.Sprintf("node-%s-ncenter", prefix), fmt.Sprintf("N-%s3", prefix), "North Atrium Junction", "corridor", "", 38.42, 13.0},
		{fmt.Sprintf("node-%s-nmid2", prefix), fmt.Sprintf("N-%s4", prefix), "North Workshop Spur", "corridor", "", 48.0, 13.0},
		{fmt.Sprintf("node-%s-ne", prefix), fmt.Sprintf("N-%s5", prefix), "NE Corridor Corner", "corridor", "", 59.5, 13.0},
		{fmt.Sprintf("node-%s-wmid", prefix), fmt.Sprintf("N-%s6", prefix), "West Corridor Hub", "corridor", "", 16.5, 22.15},
		{fmt.Sprintf("node-%s-elev", prefix), fmt.Sprintf("E-%s1", prefix), "Elevator Core", "elevator", "ELEV-CORE", 29.0, 22.15},
		{fmt.Sprintf("node-%s-center", prefix), "N-248", "Corridor Intersection", "corridor", "", 38.42, 22.15},
		{fmt.Sprintf("node-%s-emid", prefix), fmt.Sprintf("N-%s8", prefix), "East Corridor Hub", "corridor", "", 59.5, 22.15},
		{fmt.Sprintf("node-%s-sw", prefix), fmt.Sprintf("N-%s9", prefix), "SW Corridor Corner", "corridor", "", 16.5, 30.2},
		{fmt.Sprintf("node-%s-smid1", prefix), fmt.Sprintf("N-%s10", prefix), "South West Junction", "corridor", "", 29.0, 30.2},
		{fmt.Sprintf("node-%s-scenter", prefix), fmt.Sprintf("N-%s11", prefix), "Reception Junction", "corridor", "", 38.42, 30.2},
		{fmt.Sprintf("node-%s-smid2", prefix), fmt.Sprintf("N-%s12", prefix), "South East Junction", "corridor", "", 48.0, 30.2},
		{fmt.Sprintf("node-%s-se", prefix), fmt.Sprintf("N-%s13", prefix), "SE Corridor Corner", "corridor", "", 59.5, 30.2},
		{fmt.Sprintf("node-%s-server", prefix), fmt.Sprintf("RM-%s1", prefix), roomNorthLeft, "room", "", 21.0, 8.6},
		{fmt.Sprintf("node-%s-lab", prefix), fmt.Sprintf("RM-%s2", prefix), "Lab B1", "room", "", 29.8, 8.6},
		{fmt.Sprintf("node-%s-workshop", prefix), fmt.Sprintf("RM-%s3", prefix), "Workshop B4", "room", "", 48.0, 8.6},
		{fmt.Sprintf("node-%s-stair-w", prefix), fmt.Sprintf("STW-%s", prefix), "Stairwell West", "stairs", "STAIR-W", 11.5, 22.15},
		{fmt.Sprintf("node-%s-stair-e", prefix), fmt.Sprintf("STE-%s", prefix), "Stairwell East", "stairs", "STAIR-E", 65.0, 22.15},
		{fmt.Sprintf("node-%s-reception", prefix), fmt.Sprintf("RM-%s4", prefix), "Reception Lobby", "entrance", "", 38.42, 35.4},
		{fmt.Sprintf("node-%s-meeting", prefix), fmt.Sprintf("RM-%s5", prefix), "Meeting Room", "room", "", 47.2, 35.4},
		{fmt.Sprintf("node-%s-office", prefix), fmt.Sprintf("RM-%s6", prefix), "Office B2", "room", "", 56.2, 35.4},
	}
	if levelCode != "2F" {
		nodes[7].code = fmt.Sprintf("N-%s7", prefix)
	}

	for _, n := range nodes {
		if _, err := s.Exec(
			`INSERT INTO inertia_nav_nodes (id, floor_id, code, label, node_type, x_m, y_m, base_cost, connector_group, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 1.0, ?, ?)`,
			n.id, floorID, n.code, n.label, n.nodeType, n.x, n.y, n.conn, now,
		); err != nil {
			return err
		}
	}

	edgePairs := [][2]string{
		{"nw", "nmid1"}, {"nmid1", "ncenter"}, {"ncenter", "nmid2"}, {"nmid2", "ne"},
		{"nw", "wmid"}, {"wmid", "sw"}, {"ne", "emid"}, {"emid", "se"},
		{"sw", "smid1"}, {"smid1", "scenter"}, {"scenter", "smid2"}, {"smid2", "se"},
		{"ncenter", "center"}, {"center", "scenter"}, {"elev", "center"}, {"center", "emid"},
		{"wmid", "stair-w"}, {"emid", "stair-e"}, {"nmid1", "lab"}, {"nmid2", "workshop"},
		{"nw", "server"}, {"scenter", "reception"}, {"smid2", "meeting"}, {"se", "office"},
	}
	for i, ep := range edgePairs {
		if _, err := s.Exec(
			`INSERT INTO inertia_nav_edges (id, building_id, from_node_id, to_node_id, edge_type, cost_weight, bidirectional) VALUES (?, ?, ?, ?, 'walkway', 1.0, 1)`,
			fmt.Sprintf("edge-%s-%02d", prefix, i+1), "bldg-hq-block-b", fmt.Sprintf("node-%s-%s", prefix, ep[0]), fmt.Sprintf("node-%s-%s", prefix, ep[1]),
		); err != nil {
			return err
		}
	}

	digit := map[string]string{"GF": "0", "1F": "1", "2F": "2"}[levelCode]
	anchors := []struct {
		code, label, typ, bssid string
		tx                      int
		x, y, heading           float64
	}{
		{fmt.Sprintf("QR-0%s-01", digit), "QR Anchor West Corridor", "qr", "", 0, 15.2, 12.2, 90},
		{fmt.Sprintf("QR-0%s-02", digit), "QR Anchor SW Wing", "qr", "", 0, 15.2, 31.4, 0},
		{fmt.Sprintf("QR-0%s-03", digit), "Reception QR Anchor", "qr", "", 0, 38.42, 32.8, 0},
		{fmt.Sprintf("QR-0%s-04", digit), "QR Anchor NE Wing", "qr", "", 0, 60.5, 12.2, 270},
		{fmt.Sprintf("AP-%s-01", levelCode), "Cisco Meraki AP North", "wifi", fmt.Sprintf("AA:BB:CC:%s:01:10", levelCode), -42, 32.5, 12.2, 0},
		{fmt.Sprintf("AP-%s-02", levelCode), "Cisco Meraki AP South-East", "wifi", fmt.Sprintf("AA:BB:CC:%s:02:20", levelCode), -44, 59.5, 31.4, 0},
		{fmt.Sprintf("AP-%s-03", levelCode), "Cisco Meraki AP South-Core", "wifi", fmt.Sprintf("AA:BB:CC:%s:03:30", levelCode), -43, 33.0, 31.4, 0},
	}
	for i, a := range anchors {
		if _, err := s.Exec(
			`INSERT INTO inertia_anchors (id, floor_id, code, label, anchor_type, bssid, tx_power_dbm, x_m, y_m, heading_deg, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			fmt.Sprintf("anch-%s-%02d", prefix, i+1), floorID, a.code, a.label, a.typ, a.bssid, a.tx, a.x, a.y, a.heading, now,
		); err != nil {
			return err
		}
	}

	return nil
}

func (s *Store) GetBuildingBundle(buildingID string) (*models.BuildingBundle, error) {
	var b models.Building
	err := s.QueryRow(`SELECT id, name, code, origin_lat, origin_lng, rotation_deg, created_at, updated_at FROM inertia_buildings WHERE id = ?`, buildingID).
		Scan(&b.ID, &b.Name, &b.Code, &b.OriginLat, &b.OriginLng, &b.RotationDeg, &b.CreatedAt, &b.UpdatedAt)
	if err != nil {
		return nil, err
	}
	floors, err := s.ListFloors(buildingID)
	if err != nil {
		return nil, err
	}
	walls, err := s.ListWallsByBuilding(buildingID)
	if err != nil {
		return nil, err
	}
	nodes, err := s.ListNodesByBuilding(buildingID)
	if err != nil {
		return nil, err
	}
	edges, err := s.ListEdgesByBuilding(buildingID)
	if err != nil {
		return nil, err
	}
	anchors, err := s.ListAnchorsByBuilding(buildingID)
	if err != nil {
		return nil, err
	}
	var latestVer int
	_ = s.QueryRow(`SELECT COALESCE(MAX(version), 0) FROM inertia_bundle_snapshots WHERE building_id = ?`, buildingID).Scan(&latestVer)

	return &models.BuildingBundle{
		BundleVersion: latestVer + 1,
		GeneratedAt:   time.Now().UTC().Format(time.RFC3339),
		Building:      b,
		Floors:        floors,
		Walls:         walls,
		Nodes:         nodes,
		Edges:         edges,
		Anchors:       anchors,
	}, nil
}

func (s *Store) ListFloors(buildingID string) ([]models.Floor, error) {
	rows, err := s.Query(`
		SELECT id, building_id, level_code, name, elevation_m, height_m, baseline_pressure_hpa,
			cad_asset_key, cad_mime_type, cad_width_px, cad_height_px,
			helmert_scale, helmert_rotation_deg, helmert_tx, helmert_ty, helmert_accuracy_m,
			ref_p1_px_x, ref_p1_px_y, ref_p1_world_x, ref_p1_world_y,
			ref_p2_px_x, ref_p2_px_y, ref_p2_world_x, ref_p2_world_y,
			updated_at
		FROM inertia_floors WHERE building_id = ? ORDER BY elevation_m ASC`, buildingID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.Floor, 0)
	for rows.Next() {
		var f models.Floor
		if err := rows.Scan(
			&f.ID, &f.BuildingID, &f.LevelCode, &f.Name, &f.ElevationM, &f.HeightM, &f.BaselinePressureHpa,
			&f.CadAssetKey, &f.CadMimeType, &f.CadWidthPx, &f.CadHeightPx,
			&f.HelmertScale, &f.HelmertRotationDeg, &f.HelmertTx, &f.HelmertTy, &f.HelmertAccuracyM,
			&f.RefP1PxX, &f.RefP1PxY, &f.RefP1WorldX, &f.RefP1WorldY,
			&f.RefP2PxX, &f.RefP2PxY, &f.RefP2WorldX, &f.RefP2WorldY,
			&f.UpdatedAt,
		); err != nil {
			return nil, err
		}
		if f.CadAssetKey != "" {
			f.CadAssetURL = "/api/v1/assets/" + f.CadAssetKey
		}
		out = append(out, f)
	}
	return out, nil
}

func (s *Store) ListWallsByBuilding(buildingID string) ([]models.WallPolygon, error) {
	rows, err := s.Query(`
		SELECT w.id, w.floor_id, w.label, w.points_json, w.buffer_m, w.strict_avoidance, w.updated_at
		FROM inertia_wall_polygons w INNER JOIN inertia_floors f ON w.floor_id = f.id WHERE f.building_id = ?`, buildingID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.WallPolygon, 0)
	for rows.Next() {
		var w models.WallPolygon
		var ptsJSON string
		var strict int
		if err := rows.Scan(&w.ID, &w.FloorID, &w.Label, &ptsJSON, &w.BufferM, &strict, &w.UpdatedAt); err != nil {
			return nil, err
		}
		_ = json.Unmarshal([]byte(ptsJSON), &w.Points)
		w.StrictAvoidance = strict == 1
		out = append(out, w)
	}
	return out, nil
}

func (s *Store) ListNodesByBuilding(buildingID string) ([]models.NavNode, error) {
	rows, err := s.Query(`
		SELECT n.id, n.floor_id, n.code, n.label, n.node_type, n.x_m, n.y_m, n.base_cost, n.connector_group, n.updated_at
		FROM inertia_nav_nodes n INNER JOIN inertia_floors f ON n.floor_id = f.id WHERE f.building_id = ?`, buildingID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.NavNode, 0)
	for rows.Next() {
		var n models.NavNode
		if err := rows.Scan(&n.ID, &n.FloorID, &n.Code, &n.Label, &n.NodeType, &n.XM, &n.YM, &n.BaseCost, &n.ConnectorGroup, &n.UpdatedAt); err != nil {
			return nil, err
		}
		out = append(out, n)
	}
	return out, nil
}

func (s *Store) ListEdgesByBuilding(buildingID string) ([]models.NavEdge, error) {
	rows, err := s.Query(`SELECT id, building_id, from_node_id, to_node_id, edge_type, cost_weight, bidirectional FROM inertia_nav_edges WHERE building_id = ?`, buildingID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.NavEdge, 0)
	for rows.Next() {
		var e models.NavEdge
		var bi int
		if err := rows.Scan(&e.ID, &e.BuildingID, &e.FromNodeID, &e.ToNodeID, &e.EdgeType, &e.CostWeight, &bi); err != nil {
			return nil, err
		}
		e.Bidirectional = bi == 1
		out = append(out, e)
	}
	return out, nil
}

func (s *Store) ListAnchorsByBuilding(buildingID string) ([]models.Anchor, error) {
	rows, err := s.Query(`
		SELECT a.id, a.floor_id, a.code, a.label, a.anchor_type, a.bssid, a.tx_power_dbm, a.x_m, a.y_m, a.heading_deg, a.updated_at
		FROM inertia_anchors a INNER JOIN inertia_floors f ON a.floor_id = f.id WHERE f.building_id = ?`, buildingID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.Anchor, 0)
	for rows.Next() {
		var a models.Anchor
		if err := rows.Scan(&a.ID, &a.FloorID, &a.Code, &a.Label, &a.AnchorType, &a.BSSID, &a.TxPowerDbm, &a.XM, &a.YM, &a.HeadingDeg, &a.UpdatedAt); err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, nil
}

func (s *Store) ListDevices() ([]models.Device, error) {
	rows, err := s.Query(`
		SELECT d.id, d.device_code, d.display_name, COALESCE(d.owner_user_id, ''), d.hardware_model, d.floor_code, d.mode,
			d.x_m, d.y_m, d.heading_deg, d.accuracy_m, d.particle_confidence, d.weinberg_k, d.step_length_m,
			d.baro_hpa, d.battery_pct, d.imu_hz, d.wifi_ap_count, d.gnss_state, d.status, d.last_seen_at,
			COALESCE((SELECT t.particles_json FROM inertia_telemetry_logs t WHERE t.device_id = d.id ORDER BY t.recorded_at DESC LIMIT 1), '[]')
		FROM inertia_devices d ORDER BY d.status DESC, d.device_code ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]models.Device, 0)
	for rows.Next() {
		var d models.Device
		var particlesStr string
		if err := rows.Scan(
			&d.ID, &d.DeviceCode, &d.DisplayName, &d.OwnerUserID, &d.HardwareModel, &d.FloorCode, &d.Mode,
			&d.XM, &d.YM, &d.HeadingDeg, &d.AccuracyM, &d.ParticleConfidence, &d.WeinbergK, &d.StepLengthM,
			&d.BaroHpa, &d.BatteryPct, &d.ImuHz, &d.WifiApCount, &d.GnssState, &d.Status, &d.LastSeenAt,
			&particlesStr,
		); err != nil {
			return nil, err
		}
		if particlesStr != "" && particlesStr != "[]" {
			_ = json.Unmarshal([]byte(particlesStr), &d.Particles)
		}
		out = append(out, d)
	}
	return out, nil
}

// ComputeFleetKPI aggregates live metrics strictly from persisted DB records.
func (s *Store) ComputeFleetKPI() (models.FleetKPI, error) {
	var kpi models.FleetKPI
	devs, err := s.ListDevices()
	if err != nil {
		return kpi, err
	}
	var sumConf, sumDrift float64
	for _, d := range devs {
		kpi.TotalUnits++
		if d.Status == "transmitting" {
			kpi.ActiveUnits++
			sumConf += d.ParticleConfidence
			sumDrift += d.AccuracyM
		} else {
			kpi.IdleUnits++
		}
	}
	if kpi.ActiveUnits > 0 {
		kpi.AvgParticleConfidence = math.Round((sumConf/float64(kpi.ActiveUnits))*10) / 10
		kpi.MeanDriftErrorM = math.Round((sumDrift/float64(kpi.ActiveUnits))*100) / 100
	}
	since1h := time.Now().UTC().Add(-1 * time.Hour).Format(time.RFC3339)
	_ = s.QueryRow(
		`SELECT COUNT(*) FROM inertia_telemetry_logs WHERE qr_relock_code != '' AND recorded_at >= ?`,
		since1h,
	).Scan(&kpi.QrWifiRelocks1h)
	return kpi, nil
}
