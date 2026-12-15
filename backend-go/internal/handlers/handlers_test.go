package handlers

import (
	"bytes"
	"encoding/json"
	"math"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/db"
	"inertia-ips/backend/internal/middleware"
	"inertia-ips/backend/internal/storage"
	"inertia-ips/backend/internal/ws"

	"github.com/go-chi/chi/v5"
)

func newTestAPI(t *testing.T) *API {
	t.Helper()
	t.Setenv("DB_DIALECT", "sqlite")
	tmpDir := t.TempDir()
	rustfs := storage.NewRustFSStore(filepath.Join(tmpDir, "rustfs"))
	mig := `
CREATE TABLE inertia_users (id TEXT PRIMARY KEY, email TEXT UNIQUE NOT NULL, full_name TEXT NOT NULL, password_hash TEXT NOT NULL, role TEXT NOT NULL, avatar_url TEXT DEFAULT '', created_at TEXT NOT NULL);
CREATE TABLE inertia_refresh_tokens (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, token_hash TEXT NOT NULL, expires_at TEXT NOT NULL, revoked INTEGER DEFAULT 0, created_at TEXT NOT NULL);
CREATE TABLE inertia_buildings (id TEXT PRIMARY KEY, name TEXT NOT NULL, code TEXT UNIQUE NOT NULL, origin_lat REAL NOT NULL, origin_lng REAL NOT NULL, rotation_deg REAL DEFAULT 0, created_at TEXT NOT NULL, updated_at TEXT NOT NULL);
CREATE TABLE inertia_floors (id TEXT PRIMARY KEY, building_id TEXT NOT NULL, level_code TEXT NOT NULL, name TEXT NOT NULL, elevation_m REAL DEFAULT 0, height_m REAL DEFAULT 3.6, baseline_pressure_hpa REAL DEFAULT 1013.25, cad_asset_key TEXT DEFAULT '', cad_mime_type TEXT DEFAULT 'image/svg+xml', cad_width_px INTEGER DEFAULT 1200, cad_height_px INTEGER DEFAULT 700, helmert_scale REAL DEFAULT 0.042, helmert_rotation_deg REAL DEFAULT 0, helmert_tx REAL DEFAULT 0, helmert_ty REAL DEFAULT 0, helmert_accuracy_m REAL DEFAULT 0.25, ref_p1_px_x REAL DEFAULT 120, ref_p1_px_y REAL DEFAULT 120, ref_p1_world_x REAL DEFAULT 0, ref_p1_world_y REAL DEFAULT 0, ref_p2_px_x REAL DEFAULT 920, ref_p2_px_y REAL DEFAULT 540, ref_p2_world_x REAL DEFAULT 35, ref_p2_world_y REAL DEFAULT 18, updated_at TEXT NOT NULL);
CREATE TABLE inertia_wall_polygons (id TEXT PRIMARY KEY, floor_id TEXT NOT NULL, label TEXT NOT NULL, points_json TEXT NOT NULL, buffer_m REAL DEFAULT 0.4, strict_avoidance INTEGER DEFAULT 1, updated_at TEXT NOT NULL);
CREATE TABLE inertia_nav_nodes (id TEXT PRIMARY KEY, floor_id TEXT NOT NULL, code TEXT NOT NULL, label TEXT NOT NULL, node_type TEXT NOT NULL, x_m REAL NOT NULL, y_m REAL NOT NULL, base_cost REAL DEFAULT 1.0, connector_group TEXT DEFAULT '', updated_at TEXT NOT NULL);
CREATE TABLE inertia_nav_edges (id TEXT PRIMARY KEY, building_id TEXT NOT NULL, from_node_id TEXT NOT NULL, to_node_id TEXT NOT NULL, edge_type TEXT NOT NULL, cost_weight REAL DEFAULT 1.0, bidirectional INTEGER DEFAULT 1);
CREATE TABLE inertia_anchors (id TEXT PRIMARY KEY, floor_id TEXT NOT NULL, code TEXT NOT NULL, label TEXT NOT NULL, anchor_type TEXT NOT NULL, bssid TEXT DEFAULT '', tx_power_dbm INTEGER DEFAULT -45, x_m REAL NOT NULL, y_m REAL NOT NULL, heading_deg REAL DEFAULT 0, updated_at TEXT NOT NULL);
CREATE TABLE inertia_devices (id TEXT PRIMARY KEY, device_code TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL, hardware_model TEXT NOT NULL, user_id TEXT DEFAULT '', building_id TEXT NOT NULL, floor_code TEXT NOT NULL, x_m REAL NOT NULL, y_m REAL NOT NULL, heading_deg REAL DEFAULT 0, accuracy_m REAL DEFAULT 1.0, mode TEXT DEFAULT 'pdr', imu_accel_rms REAL DEFAULT 0, baro_hpa REAL DEFAULT 1013.25, wifi_ap_count INTEGER DEFAULT 0, particle_confidence REAL DEFAULT 90, battery_pct INTEGER DEFAULT 100, status TEXT DEFAULT 'transmitting', last_seen_at TEXT NOT NULL);
CREATE TABLE inertia_telemetry_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT NOT NULL, floor_code TEXT NOT NULL, x_m REAL NOT NULL, y_m REAL NOT NULL, heading_deg REAL DEFAULT 0, accuracy_m REAL DEFAULT 1.0, confidence REAL DEFAULT 90, imu_accel_rms REAL DEFAULT 0, baro_hpa REAL DEFAULT 1013.25, wifi_rssi_json TEXT DEFAULT '{}', qr_relock_code TEXT DEFAULT '', particles_json TEXT DEFAULT '[]', recorded_at TEXT NOT NULL);
CREATE TABLE inertia_bundle_snapshots (id TEXT PRIMARY KEY, building_id TEXT NOT NULL, version INTEGER NOT NULL, storage_key TEXT NOT NULL, node_count INTEGER NOT NULL, edge_count INTEGER NOT NULL, wall_count INTEGER NOT NULL, anchor_count INTEGER NOT NULL, created_by TEXT NOT NULL, created_at TEXT NOT NULL);
`
	store, err := db.OpenAndMigrate(filepath.Join(tmpDir, "test.db"), mig, rustfs)
	if err != nil {
		t.Fatalf("open test db: %v", err)
	}
	t.Cleanup(func() { _ = store.DB.Close() })

	authSvc := auth.NewService()
	col := middleware.NewTelemetryCollector()
	hub := ws.NewHub(store, authSvc, col)
	return &API{Store: store, Auth: authSvc, Storage: rustfs, Hub: hub, Collector: col}
}

func TestCompute2PointHelmert(t *testing.T) {
	res, err := compute2PointHelmert(100, 100, 10, 10, 600, 100, 60, 10)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if math.Abs(res.Scale-0.1) > 1e-6 {
		t.Fatalf("expected scale 0.1, got %f", res.Scale)
	}
	if math.Abs(res.RotationDeg) > 1e-4 {
		t.Fatalf("expected 0 deg rotation, got %f", res.RotationDeg)
	}
	if _, err := compute2PointHelmert(10, 10, 0, 0, 10, 10, 5, 5); err == nil {
		t.Fatal("expected error for identical pixel reference points")
	}
}

func TestSniffCADMime(t *testing.T) {
	if ct, ok := sniffCADMime(".png", []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0x00}); !ok || ct != "image/png" {
		t.Fatalf("expected valid PNG detection, got %q %v", ct, ok)
	}
	if _, ok := sniffCADMime(".png", []byte("not-a-png")); ok {
		t.Fatal("expected invalid PNG signature to be rejected")
	}
	if _, ok := sniffCADMime(".svg", []byte(`<svg><script>alert(1)</script></svg>`)); ok {
		t.Fatal("expected SVG containing script tag to be rejected")
	}
}

func TestBootstrapRegistrationAndNotFoundDeletes(t *testing.T) {
	api := newTestAPI(t)

	// Fresh DB with no INITIAL_ADMIN_* env vars has 0 users and requires bootstrap.
	req := httptest.NewRequest(http.MethodGet, "/api/v1/auth/bootstrap-status", nil)
	rec := httptest.NewRecorder()
	api.BootstrapStatus(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", rec.Code)
	}
	var boot struct {
		RequiresBootstrap bool `json:"requiresBootstrap"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &boot)
	if !boot.RequiresBootstrap {
		t.Fatal("expected requiresBootstrap=true on fresh database")
	}

	// First registered user becomes admin; second becomes field_user.
	firstBody := bytes.NewBufferString(`{"email":"first@inertia.local","fullName":"First Admin","password":"StrongPass123"}`)
	r1 := httptest.NewRequest(http.MethodPost, "/api/v1/auth/register", firstBody)
	w1 := httptest.NewRecorder()
	api.Register(w1, r1)
	if w1.Code != http.StatusCreated {
		t.Fatalf("expected 201 for first register, got %d (%s)", w1.Code, w1.Body.String())
	}
	var auth1 struct {
		User struct {
			Role string `json:"role"`
		} `json:"user"`
	}
	_ = json.Unmarshal(w1.Body.Bytes(), &auth1)
	if auth1.User.Role != "admin" {
		t.Fatalf("expected first user role admin, got %q", auth1.User.Role)
	}

	secondBody := bytes.NewBufferString(`{"email":"second@inertia.local","fullName":"Field User","password":"StrongPass123"}`)
	r2 := httptest.NewRequest(http.MethodPost, "/api/v1/auth/register", secondBody)
	w2 := httptest.NewRecorder()
	api.Register(w2, r2)
	if w2.Code != http.StatusCreated {
		t.Fatalf("expected 201 for second register, got %d", w2.Code)
	}
	var auth2 struct {
		User struct {
			Role string `json:"role"`
		} `json:"user"`
	}
	_ = json.Unmarshal(w2.Body.Bytes(), &auth2)
	if auth2.User.Role != "field_user" {
		t.Fatalf("expected second user role field_user, got %q", auth2.User.Role)
	}

	// Non-existent delete should return 404.
	router := chi.NewRouter()
	router.Delete("/api/v1/nodes/{nodeId}", api.DeleteNode)
	wDel := httptest.NewRecorder()
	router.ServeHTTP(wDel, httptest.NewRequest(http.MethodDelete, "/api/v1/nodes/missing-id", nil))
	if wDel.Code != http.StatusNotFound {
		t.Fatalf("expected 404 deleting missing node, got %d", wDel.Code)
	}
}
