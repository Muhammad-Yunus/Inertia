package handlers

import (
	"bytes"
	"encoding/json"
	"math"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/db"
	"inertia-ips/backend/internal/middleware"
	"inertia-ips/backend/internal/models"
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
CREATE TABLE inertia_devices (id TEXT PRIMARY KEY, device_code TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL, owner_user_id TEXT DEFAULT '', hardware_model TEXT NOT NULL, floor_code TEXT NOT NULL, mode TEXT DEFAULT 'PDR+PF', x_m REAL NOT NULL, y_m REAL NOT NULL, heading_deg REAL DEFAULT 0, accuracy_m REAL DEFAULT 0.85, particle_confidence REAL DEFAULT 94.2, weinberg_k REAL DEFAULT 0.48, step_length_m REAL DEFAULT 0.68, baro_hpa REAL DEFAULT 1012.4, battery_pct INTEGER DEFAULT 85, imu_hz INTEGER DEFAULT 50, wifi_ap_count INTEGER DEFAULT 6, gnss_state TEXT DEFAULT 'Standby', status TEXT DEFAULT 'transmitting', last_seen_at TEXT NOT NULL);
CREATE TABLE inertia_telemetry_logs (id TEXT PRIMARY KEY, device_id TEXT NOT NULL, floor_code TEXT NOT NULL, x_m REAL NOT NULL, y_m REAL NOT NULL, heading_deg REAL DEFAULT 0, accuracy_m REAL DEFAULT 1.0, confidence REAL DEFAULT 90, imu_accel_rms REAL DEFAULT 0, baro_hpa REAL DEFAULT 1013.25, wifi_rssi_json TEXT DEFAULT '{}', qr_relock_code TEXT DEFAULT '', particles_json TEXT DEFAULT '[]', recorded_at TEXT NOT NULL);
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

func TestEdgeCases_PasswordFloorEdgeGraphAndBatteryZero(t *testing.T) {
	api := newTestAPI(t)

	// 1) Password > 72 bytes should return 400 Bad Request (never 500)
	longPass := strings.Repeat("a", 80)
	regBody := bytes.NewBufferString(`{"email":"long@inertia.local","fullName":"Long Pass","password":"` + longPass + `"}`)
	regRec := httptest.NewRecorder()
	api.Register(regRec, httptest.NewRequest(http.MethodPost, "/api/v1/auth/register", regBody))
	if regRec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for >72 byte password, got %d (%s)", regRec.Code, regRec.Body.String())
	}

	router := chi.NewRouter()
	router.Post("/api/v1/buildings", api.CreateBuilding)
	router.Post("/api/v1/buildings/{id}/floors", api.CreateFloor)
	router.Put("/api/v1/buildings/{id}/floors/{floorId}", api.UpdateFloor)
	router.Post("/api/v1/floors/{floorId}/nodes", api.CreateNode)
	router.Post("/api/v1/buildings/{id}/edges", api.CreateEdge)
	router.Post("/api/v1/buildings/{id}/validate-graph", api.ValidateGraph)
	router.Post("/api/v1/floors/{floorId}/walls", api.CreateWall)

	// 2) Create two buildings B1 & B2
	var b1, b2 models.Building
	for idx, code := range []string{"BLDG-A", "BLDG-B"} {
		rec := httptest.NewRecorder()
		body := bytes.NewBufferString(`{"name":"Building ` + code + `","code":"` + code + `","originLat":-6.2,"originLng":106.8,"rotationDeg":0}`)
		router.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings", body))
		if rec.Code != http.StatusCreated {
			t.Fatalf("create building %s failed: %d (%s)", code, rec.Code, rec.Body.String())
		}
		if idx == 0 {
			_ = json.Unmarshal(rec.Body.Bytes(), &b1)
		} else {
			_ = json.Unmarshal(rec.Body.Bytes(), &b2)
		}
	}

	// 3) Create second floor F2 on B1 and test duplicate levelCode update rejection
	f2Rec := httptest.NewRecorder()
	router.ServeHTTP(f2Rec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/floors", bytes.NewBufferString(`{"levelCode":"L2","name":"Level 2","elevationM":3.6,"heightM":3.6}`)))
	if f2Rec.Code != http.StatusCreated {
		t.Fatalf("create L2 failed: %d", f2Rec.Code)
	}
	var f2 models.Floor
	_ = json.Unmarshal(f2Rec.Body.Bytes(), &f2)

	dupUpd := httptest.NewRecorder()
	router.ServeHTTP(dupUpd, httptest.NewRequest(http.MethodPut, "/api/v1/buildings/"+b1.ID+"/floors/"+f2.ID, bytes.NewBufferString(`{"levelCode":"GF","name":"Dup GF","elevationM":3.6,"heightM":3.6}`)))
	if dupUpd.Code != http.StatusConflict {
		t.Fatalf("expected 409 for duplicate floor levelCode on update, got %d (%s)", dupUpd.Code, dupUpd.Body.String())
	}

	// 4) Cross-building edge creation must fail with 404
	bundle1, _ := api.Store.GetBuildingBundle(b1.ID)
	bundle2, _ := api.Store.GetBuildingBundle(b2.ID)
	crossRec := httptest.NewRecorder()
	crossBody := `{"fromNodeId":"` + bundle1.Nodes[0].ID + `","toNodeId":"` + bundle2.Nodes[0].ID + `","edgeType":"walkway","costWeight":1}`
	router.ServeHTTP(crossRec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/edges", bytes.NewBufferString(crossBody)))
	if crossRec.Code != http.StatusNotFound {
		t.Fatalf("expected 404 for cross-building edge, got %d (%s)", crossRec.Code, crossRec.Body.String())
	}

	// 5) ValidateGraph: even if an isolated waypoint exists, connected component nodes should not be falsely marked disconnected,
	//    and a node placed inside a strict wall polygon should be flagged.
	b1FloorID := bundle1.Floors[0].ID
	n1Rec := httptest.NewRecorder()
	router.ServeHTTP(n1Rec, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+b1FloorID+"/nodes", bytes.NewBufferString(`{"code":"WP-B","label":"Hall B","nodeType":"corridor","xM":42,"yM":35}`)))
	if n1Rec.Code != http.StatusCreated {
		t.Fatalf("create corridor node failed: %d (%s)", n1Rec.Code, n1Rec.Body.String())
	}
	var wpB struct {
		Node models.NavNode `json:"node"`
	}
	_ = json.Unmarshal(n1Rec.Body.Bytes(), &wpB)

	edgeOK := httptest.NewRecorder()
	router.ServeHTTP(edgeOK, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/edges", bytes.NewBufferString(`{"fromNodeId":"`+bundle1.Nodes[0].ID+`","toNodeId":"`+wpB.Node.ID+`","edgeType":"walkway"}`)))
	if edgeOK.Code != http.StatusCreated {
		t.Fatalf("expected 201 for valid edge, got %d (%s)", edgeOK.Code, edgeOK.Body.String())
	}

	isoRec := httptest.NewRecorder()
	router.ServeHTTP(isoRec, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+b1FloorID+"/nodes", bytes.NewBufferString(`{"code":"ISO-1","label":"Isolated","nodeType":"corridor","xM":12,"yM":12}`)))
	if isoRec.Code != http.StatusCreated {
		t.Fatalf("create isolated node failed: %d (%s)", isoRec.Code, isoRec.Body.String())
	}

	wallRec := httptest.NewRecorder()
	router.ServeHTTP(wallRec, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+b1FloorID+"/walls", bytes.NewBufferString(`{"label":"Blocked Box","points":[{"x":10,"y":10},{"x":15,"y":10},{"x":15,"y":15},{"x":10,"y":15}],"strictAvoidance":true}`)))
	if wallRec.Code != http.StatusCreated {
		t.Fatalf("create wall failed: %d", wallRec.Code)
	}

	valRec := httptest.NewRecorder()
	router.ServeHTTP(valRec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/validate-graph", nil))
	if valRec.Code != http.StatusOK {
		t.Fatalf("validate graph failed: %d", valRec.Code)
	}
	var report models.GraphValidationReport
	_ = json.Unmarshal(valRec.Body.Bytes(), &report)
	if len(report.DisconnectedNodes) != 1 || report.DisconnectedNodes[0] != "ISO-1" {
		t.Fatalf("expected only ISO-1 disconnected, got %+v", report.DisconnectedNodes)
	}
	if len(report.WallIntersections) == 0 {
		t.Fatalf("expected ValidateGraph to flag ISO-1 placed inside Blocked Box")
	}

	// 6) Explicit 0% battery uplink must update stored battery percentage to 0
	zero := 0
	_, err := api.Hub.IngestUplink(models.TelemetryUplinkPayload{
		DeviceCode: "DEV-ZERO-BAT", FloorCode: "GF", XM: 38, YM: 35, AccuracyM: 0.9, BatteryPct: &zero,
	})
	if err != nil {
		t.Fatalf("IngestUplink failed: %v", err)
	}
	var storedBat int
	if err := api.Store.QueryRow(`SELECT battery_pct FROM inertia_devices WHERE device_code = ?`, "DEV-ZERO-BAT").Scan(&storedBat); err != nil {
		t.Fatalf("query stored device failed: %v", err)
	}
	if storedBat != 0 {
		t.Fatalf("expected battery_pct=0, got %d", storedBat)
	}
}

func TestEdgeCases_ControlPlaneAndBackend(t *testing.T) {
	api := newTestAPI(t)

	// 1) Refresh token single-use rotation
	regRec := httptest.NewRecorder()
	regReq := httptest.NewRequest(http.MethodPost, "/api/v1/auth/register", bytes.NewBufferString(`{"email":"rot@inertia.local","fullName":"Rotate Test","password":"StrongPass123"}`))
	api.Register(regRec, regReq)
	if regRec.Code != http.StatusCreated {
		t.Fatalf("register failed: %d (%s)", regRec.Code, regRec.Body.String())
	}
	var regResp models.AuthResponse
	_ = json.Unmarshal(regRec.Body.Bytes(), &regResp)

	ref1 := httptest.NewRecorder()
	api.Refresh(ref1, httptest.NewRequest(http.MethodPost, "/api/v1/auth/refresh", bytes.NewBufferString(`{"refreshToken":"`+regResp.RefreshToken+`"}`)))
	if ref1.Code != http.StatusOK {
		t.Fatalf("first refresh failed: %d (%s)", ref1.Code, ref1.Body.String())
	}
	ref2 := httptest.NewRecorder()
	api.Refresh(ref2, httptest.NewRequest(http.MethodPost, "/api/v1/auth/refresh", bytes.NewBufferString(`{"refreshToken":"`+regResp.RefreshToken+`"}`)))
	if ref2.Code != http.StatusUnauthorized {
		t.Fatalf("reusing rotated refresh token must return 401, got %d", ref2.Code)
	}

	// 2) SVG extended payload validation
	longSvg := `<svg xmlns="http://www.w3.org/2000/svg">` + strings.Repeat(" ", 3000) + `<script>alert(1)</script></svg>`
	if _, ok := sniffCADMime(".svg", []byte(longSvg)); ok {
		t.Fatal("expected SVG with script beyond 2KB to be rejected")
	}
	if _, ok := sniffCADMime(".svg", []byte(`<svg><foreignObject></foreignObject></svg>`)); ok {
		t.Fatal("expected SVG with foreignObject to be rejected")
	}
	if _, ok := sniffCADMime(".svg", []byte(`<svg onload="fetch('x')"></svg>`)); ok {
		t.Fatal("expected SVG with inline event handler to be rejected")
	}

	router := chi.NewRouter()
	router.Post("/api/v1/buildings", api.CreateBuilding)
	router.Post("/api/v1/buildings/{id}/floors", api.CreateFloor)
	router.Put("/api/v1/buildings/{id}/floors/{floorId}/helmert", api.UpdateHelmert)
	router.Post("/api/v1/floors/{floorId}/nodes", api.CreateNode)
	router.Post("/api/v1/floors/{floorId}/walls", api.CreateWall)
	router.Post("/api/v1/buildings/{id}/edges", api.CreateEdge)
	router.Post("/api/v1/buildings/{id}/validate-graph", api.ValidateGraph)

	// 3) Building lat/lng bounds check
	badGeoRec := httptest.NewRecorder()
	router.ServeHTTP(badGeoRec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings", bytes.NewBufferString(`{"name":"Bad Geo","code":"BADGEO","originLat":95,"originLng":106.8}`)))
	if badGeoRec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for out-of-range latitude, got %d", badGeoRec.Code)
	}

	// Create two valid buildings B1 & B2
	var b1, b2 models.Building
	for idx, code := range []string{"B-ONE", "B-TWO"} {
		rec := httptest.NewRecorder()
		router.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings", bytes.NewBufferString(`{"name":"Bldg `+code+`","code":"`+code+`","originLat":-6.2,"originLng":106.8}`)))
		if rec.Code != http.StatusCreated {
			t.Fatalf("create %s failed: %d", code, rec.Code)
		}
		if idx == 0 {
			_ = json.Unmarshal(rec.Body.Bytes(), &b1)
		} else {
			_ = json.Unmarshal(rec.Body.Bytes(), &b2)
		}
	}
	bundle1, _ := api.Store.GetBuildingBundle(b1.ID)
	bundle2, _ := api.Store.GetBuildingBundle(b2.ID)

	// 4) Floor height/pressure bounds
	badFloor := httptest.NewRecorder()
	router.ServeHTTP(badFloor, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/floors", bytes.NewBufferString(`{"levelCode":"L9","name":"Tall","elevationM":10,"heightM":65}`)))
	if badFloor.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for heightM > 50, got %d", badFloor.Code)
	}

	// 5) UpdateHelmert enforces building ownership
	helmMismatch := httptest.NewRecorder()
	helmBody := `{"refP1PxX":100,"refP1PxY":100,"refP1WorldX":10,"refP1WorldY":10,"refP2PxX":500,"refP2PxY":100,"refP2WorldX":50,"refP2WorldY":10}`
	router.ServeHTTP(helmMismatch, httptest.NewRequest(http.MethodPut, "/api/v1/buildings/"+b2.ID+"/floors/"+bundle1.Floors[0].ID+"/helmert", bytes.NewBufferString(helmBody)))
	if helmMismatch.Code != http.StatusNotFound {
		t.Fatalf("expected 404 when updating helmert across mismatched building, got %d", helmMismatch.Code)
	}

	// 6) CreateNode ignores cross-building connectToNodeId
	nodeRec := httptest.NewRecorder()
	nodeBody := `{"code":"N-ISO","label":"Isolated","nodeType":"corridor","xM":20,"yM":20,"connectToNodeId":"` + bundle2.Nodes[0].ID + `"}`
	router.ServeHTTP(nodeRec, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+bundle1.Floors[0].ID+"/nodes", bytes.NewBufferString(nodeBody)))
	if nodeRec.Code != http.StatusCreated {
		t.Fatalf("create node failed: %d", nodeRec.Code)
	}
	var created struct {
		Node models.NavNode  `json:"node"`
		Edge *models.NavEdge `json:"edge"`
	}
	_ = json.Unmarshal(nodeRec.Body.Bytes(), &created)
	if created.Edge != nil {
		t.Fatalf("expected nil edge when connectToNodeId belongs to another building, got %+v", created.Edge)
	}

	// 7) ValidateGraph catches collinear / midpoint wall crossing
	wRec := httptest.NewRecorder()
	router.ServeHTTP(wRec, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+bundle1.Floors[0].ID+"/walls", bytes.NewBufferString(`{"label":"Collinear Wall","points":[{"x":24,"y":24},{"x":30,"y":24},{"x":30,"y":28},{"x":24,"y":28}],"strictAvoidance":true}`)))
	if wRec.Code != http.StatusCreated {
		t.Fatalf("create wall failed: %d", wRec.Code)
	}
	nLeft := httptest.NewRecorder()
	router.ServeHTTP(nLeft, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+bundle1.Floors[0].ID+"/nodes", bytes.NewBufferString(`{"code":"N-L","label":"Left","nodeType":"corridor","xM":22,"yM":26}`)))
	var resLeft struct{ Node models.NavNode `json:"node"` }
	_ = json.Unmarshal(nLeft.Body.Bytes(), &resLeft)

	nRight := httptest.NewRecorder()
	router.ServeHTTP(nRight, httptest.NewRequest(http.MethodPost, "/api/v1/floors/"+bundle1.Floors[0].ID+"/nodes", bytes.NewBufferString(`{"code":"N-R","label":"Right","nodeType":"corridor","xM":32,"yM":26,"connectToNodeId":"`+resLeft.Node.ID+`"}`)))
	if nRight.Code != http.StatusCreated {
		t.Fatalf("create right node failed: %d", nRight.Code)
	}
	valRec := httptest.NewRecorder()
	router.ServeHTTP(valRec, httptest.NewRequest(http.MethodPost, "/api/v1/buildings/"+b1.ID+"/validate-graph", nil))
	var report models.GraphValidationReport
	_ = json.Unmarshal(valRec.Body.Bytes(), &report)
	if len(report.WallIntersections) == 0 {
		t.Fatalf("expected ValidateGraph to detect N-L -> N-R crossing Collinear Wall")
	}

	// 8) Stale device >25s automatically transitions to idle + CSV formula neutralization
	if _, err := api.Hub.IngestUplink(models.TelemetryUplinkPayload{
		DeviceCode: "=CMD|'/C calc'!A0", FloorCode: "GF", XM: 10, YM: 10, AccuracyM: 0.7,
	}); err != nil {
		t.Fatalf("IngestUplink failed: %v", err)
	}
	oldTs := time.Now().UTC().Add(-45 * time.Second).Format(time.RFC3339Nano)
	if _, err := api.Store.Exec(`UPDATE inertia_devices SET last_seen_at = ? WHERE device_code = ?`, oldTs, "=CMD|'/C calc'!A0"); err != nil {
		t.Fatalf("backdate last_seen_at failed: %v", err)
	}
	kpi, err := api.Store.ComputeFleetKPI()
	if err != nil {
		t.Fatalf("ComputeFleetKPI failed: %v", err)
	}
	if kpi.IdleUnits < 1 {
		t.Fatalf("expected stale device to increment IdleUnits, got %+v", kpi)
	}
	csvRec := httptest.NewRecorder()
	api.ExportFleetCSV(csvRec, httptest.NewRequest(http.MethodGet, "/api/v1/fleet/export.csv", nil))
	if !strings.Contains(csvRec.Body.String(), "'=CMD") {
		t.Fatalf("expected CSV output to neutralize formula prefix, got %s", csvRec.Body.String())
	}
}
