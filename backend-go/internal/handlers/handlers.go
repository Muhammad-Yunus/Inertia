package handlers

import (
	"bytes"
	"database/sql"
	"encoding/csv"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/mail"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/db"
	"inertia-ips/backend/internal/middleware"
	"inertia-ips/backend/internal/models"
	"inertia-ips/backend/internal/storage"
	"inertia-ips/backend/internal/ws"

	"github.com/go-chi/chi/v5"
	"github.com/google/uuid"
)

type API struct {
	Store     *db.Store
	Auth      *auth.Service
	Storage   *storage.RustFSStore
	Hub       *ws.Hub
	Collector *middleware.TelemetryCollector
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}

func (a *API) Health(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"status":          "ok",
		"service":         "inertia-ips-go",
		"dbDialect":       a.Store.Dialect,
		"rustfsBucket":    a.Storage.BucketName(),
		"rustfsRegion":    a.Storage.Region(),
		"rustfsS3Active":  a.Storage.IsS3Active(),
		"gmapsConfigured": strings.TrimSpace(os.Getenv("GMAPS_API_KEY")) != "",
		"timestamp":       time.Now().UTC().Format(time.RFC3339),
	})
}

func (a *API) SystemStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, models.SystemStatus{
		Service:         "inertia-ips-go",
		DBDialect:       a.Store.Dialect,
		DBHost:          maskHost(a.Store.DBHost),
		DBName:          a.Store.DBName,
		RustFSEndpoint:  maskEndpoint(a.Storage.Endpoint()),
		RustFSRegion:    a.Storage.Region(),
		RustFSBucket:    a.Storage.BucketName(),
		RustFSS3Active:  a.Storage.IsS3Active(),
		GMapsConfigured: strings.TrimSpace(os.Getenv("GMAPS_API_KEY")) != "",
		Metrics:         a.Collector.Snapshot(),
	})
}

func maskHost(host string) string {
	h := strings.TrimSpace(host)
	if h == "" || h == "local-file" || h == "127.0.0.1" || h == "localhost" {
		return h
	}
	return "managed-remote"
}

func maskEndpoint(ep string) string {
	trimmed := strings.TrimSpace(ep)
	if trimmed == "" {
		return ""
	}
	u, err := url.Parse(trimmed)
	if err != nil {
		return "s3-configured"
	}
	if u.Hostname() == "127.0.0.1" || u.Hostname() == "localhost" {
		return trimmed
	}
	return fmt.Sprintf("%s://s3-managed", u.Scheme)
}

func (a *API) Login(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email    string `json:"email"`
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid request body")
		return
	}
	email := strings.ToLower(strings.TrimSpace(req.Email))
	if email == "" || req.Password == "" {
		writeErr(w, http.StatusBadRequest, "email and password are required")
		return
	}

	var u models.User
	var passHash string
	err := a.Store.QueryRow(
		`SELECT id, email, full_name, password_hash, role, avatar_url, created_at FROM inertia_users WHERE LOWER(email) = ?`,
		email,
	).Scan(&u.ID, &u.Email, &u.FullName, &passHash, &u.Role, &u.AvatarURL, &u.CreatedAt)
	if err != nil || !auth.VerifyPassword(passHash, req.Password) {
		writeErr(w, http.StatusUnauthorized, "invalid credentials")
		return
	}

	resp, err := a.issueTokenPair(u)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to issue tokens")
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (a *API) BootstrapStatus(w http.ResponseWriter, r *http.Request) {
	var count int
	if err := a.Store.QueryRow(`SELECT COUNT(*) FROM inertia_users`).Scan(&count); err != nil {
		writeErr(w, http.StatusInternalServerError, "failed checking user store")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"requiresBootstrap": count == 0})
}

func (a *API) Register(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email    string `json:"email"`
		FullName string `json:"fullName"`
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid request body")
		return
	}
	email := strings.ToLower(strings.TrimSpace(req.Email))
	fullName := strings.TrimSpace(req.FullName)
	if email == "" || fullName == "" || len(req.Password) < 8 {
		writeErr(w, http.StatusBadRequest, "valid email, fullName, and password (>=8 chars) required")
		return
	}
	if _, err := mail.ParseAddress(email); err != nil || !strings.Contains(email, ".") {
		writeErr(w, http.StatusBadRequest, "invalid email address format")
		return
	}
	hash, err := auth.HashPassword(req.Password)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to hash password")
		return
	}
	var existingUsers int
	if err := a.Store.QueryRow(`SELECT COUNT(*) FROM inertia_users`).Scan(&existingUsers); err != nil {
		writeErr(w, http.StatusInternalServerError, "failed verifying registration policy")
		return
	}
	assignedRole := "field_user"
	if existingUsers == 0 {
		assignedRole = "admin"
	}
	now := time.Now().UTC().Format(time.RFC3339)
	u := models.User{ID: uuid.NewString(), Email: email, FullName: fullName, Role: assignedRole, CreatedAt: now}
	if _, err := a.Store.Exec(
		`INSERT INTO inertia_users (id, email, full_name, password_hash, role, avatar_url, created_at) VALUES (?, ?, ?, ?, ?, '', ?)`,
		u.ID, u.Email, u.FullName, hash, u.Role, now,
	); err != nil {
		writeErr(w, http.StatusConflict, "email already registered")
		return
	}
	resp, err := a.issueTokenPair(u)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to issue tokens")
		return
	}
	writeJSON(w, http.StatusCreated, resp)
}

func (a *API) Refresh(w http.ResponseWriter, r *http.Request) {
	var req struct {
		RefreshToken string `json:"refreshToken"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || strings.TrimSpace(req.RefreshToken) == "" {
		writeErr(w, http.StatusBadRequest, "refreshToken is required")
		return
	}
	tokenHash := auth.HashRefreshToken(req.RefreshToken)
	var tokenID, userID, expiresAt string
	var revoked int
	err := a.Store.QueryRow(`SELECT id, user_id, expires_at, revoked FROM inertia_refresh_tokens WHERE token_hash = ?`, tokenHash).
		Scan(&tokenID, &userID, &expiresAt, &revoked)
	if err != nil || revoked != 0 {
		writeErr(w, http.StatusUnauthorized, "invalid or revoked refresh token")
		return
	}
	expTime, err := time.Parse(time.RFC3339, expiresAt)
	if err != nil || time.Now().UTC().After(expTime) {
		writeErr(w, http.StatusUnauthorized, "refresh token expired")
		return
	}
	_, _ = a.Store.Exec(`UPDATE inertia_refresh_tokens SET revoked = 1 WHERE id = ?`, tokenID)
	var u models.User
	err = a.Store.QueryRow(`SELECT id, email, full_name, role, avatar_url, created_at FROM inertia_users WHERE id = ?`, userID).
		Scan(&u.ID, &u.Email, &u.FullName, &u.Role, &u.AvatarURL, &u.CreatedAt)
	if err != nil {
		writeErr(w, http.StatusUnauthorized, "user not found")
		return
	}
	resp, err := a.issueTokenPair(u)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to rotate tokens")
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (a *API) Logout(w http.ResponseWriter, r *http.Request) {
	var req struct {
		RefreshToken string `json:"refreshToken"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err == nil && strings.TrimSpace(req.RefreshToken) != "" {
		_, _ = a.Store.Exec(`UPDATE inertia_refresh_tokens SET revoked = 1 WHERE token_hash = ?`, auth.HashRefreshToken(req.RefreshToken))
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "logged_out"})
}

func (a *API) Me(w http.ResponseWriter, r *http.Request) {
	claims, ok := auth.ClaimsFromContext(r.Context())
	if !ok {
		writeErr(w, http.StatusUnauthorized, "unauthorized")
		return
	}
	var u models.User
	err := a.Store.QueryRow(`SELECT id, email, full_name, role, avatar_url, created_at FROM inertia_users WHERE id = ?`, claims.UserID).
		Scan(&u.ID, &u.Email, &u.FullName, &u.Role, &u.AvatarURL, &u.CreatedAt)
	if err != nil {
		writeErr(w, http.StatusNotFound, "user not found")
		return
	}
	writeJSON(w, http.StatusOK, u)
}

func (a *API) issueTokenPair(u models.User) (*models.AuthResponse, error) {
	access, ttl, err := a.Auth.IssueAccessToken(u.ID, u.Email, u.FullName, u.Role)
	if err != nil {
		return nil, err
	}
	rawRefresh, err := auth.GenerateRandomToken()
	if err != nil {
		return nil, err
	}
	now := time.Now().UTC()
	_, err = a.Store.Exec(
		`INSERT INTO inertia_refresh_tokens (id, user_id, token_hash, expires_at, revoked, created_at) VALUES (?, ?, ?, ?, 0, ?)`,
		uuid.NewString(), u.ID, auth.HashRefreshToken(rawRefresh), now.Add(7*24*time.Hour).Format(time.RFC3339), now.Format(time.RFC3339),
	)
	if err != nil {
		return nil, err
	}
	return &models.AuthResponse{AccessToken: access, RefreshToken: rawRefresh, ExpiresInSec: ttl, User: u}, nil
}

func (a *API) ListBuildings(w http.ResponseWriter, r *http.Request) {
	rows, err := a.Store.Query(`SELECT id, name, code, origin_lat, origin_lng, rotation_deg, created_at, updated_at FROM inertia_buildings ORDER BY name ASC`)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer rows.Close()
	out := make([]models.Building, 0)
	for rows.Next() {
		var b models.Building
		if err := rows.Scan(&b.ID, &b.Name, &b.Code, &b.OriginLat, &b.OriginLng, &b.RotationDeg, &b.CreatedAt, &b.UpdatedAt); err == nil {
			out = append(out, b)
		}
	}
	writeJSON(w, http.StatusOK, out)
}

func (a *API) GetBuildingBundle(w http.ResponseWriter, r *http.Request) {
	buildingID := chi.URLParam(r, "id")
	bundle, err := a.Store.GetBuildingBundle(buildingID)
	if err != nil {
		if err == sql.ErrNoRows {
			writeErr(w, http.StatusNotFound, "building not found")
			return
		}
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, bundle)
}

func (a *API) PublishBundleSnapshot(w http.ResponseWriter, r *http.Request) {
	buildingID := chi.URLParam(r, "id")
	claims, _ := auth.ClaimsFromContext(r.Context())
	actor := "system"
	if claims != nil {
		actor = claims.Email
	}
	bundle, err := a.Store.GetBuildingBundle(buildingID)
	if err != nil {
		writeErr(w, http.StatusNotFound, "building not found")
		return
	}
	key := fmt.Sprintf("bundles/%s-v%d.json", buildingID, bundle.BundleVersion)
	bundle.StorageKey = key
	data, err := json.MarshalIndent(bundle, "", "  ")
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to serialize bundle")
		return
	}
	if err := a.Storage.PutObject(r.Context(), key, data, "application/json"); err != nil {
		writeErr(w, http.StatusInternalServerError, "failed to persist bundle to RustFS")
		return
	}
	snap := models.BundleSnapshot{
		ID:          uuid.NewString(),
		BuildingID:  buildingID,
		Version:     bundle.BundleVersion,
		StorageKey:  key,
		NodeCount:   len(bundle.Nodes),
		EdgeCount:   len(bundle.Edges),
		WallCount:   len(bundle.Walls),
		AnchorCount: len(bundle.Anchors),
		CreatedBy:   actor,
		CreatedAt:   time.Now().UTC().Format(time.RFC3339),
	}
	_, err = a.Store.Exec(
		`INSERT INTO inertia_bundle_snapshots (id, building_id, version, storage_key, node_count, edge_count, wall_count, anchor_count, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		snap.ID, snap.BuildingID, snap.Version, snap.StorageKey, snap.NodeCount, snap.EdgeCount, snap.WallCount, snap.AnchorCount, snap.CreatedBy, snap.CreatedAt,
	)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"snapshot": snap, "bundle": bundle})
}

func (a *API) ListBundleSnapshots(w http.ResponseWriter, r *http.Request) {
	buildingID := chi.URLParam(r, "id")
	rows, err := a.Store.Query(`
		SELECT id, building_id, version, storage_key, node_count, edge_count, wall_count, anchor_count, created_by, created_at
		FROM inertia_bundle_snapshots WHERE building_id = ? ORDER BY version DESC LIMIT 20`, buildingID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer rows.Close()
	out := make([]models.BundleSnapshot, 0)
	for rows.Next() {
		var s models.BundleSnapshot
		if err := rows.Scan(&s.ID, &s.BuildingID, &s.Version, &s.StorageKey, &s.NodeCount, &s.EdgeCount, &s.WallCount, &s.AnchorCount, &s.CreatedBy, &s.CreatedAt); err == nil {
			out = append(out, s)
		}
	}
	writeJSON(w, http.StatusOK, out)
}

func areFinite(vals ...float64) bool {
	for _, v := range vals {
		if math.IsNaN(v) || math.IsInf(v, 0) {
			return false
		}
	}
	return true
}

func (a *API) ensureFloorExists(floorID string) (string, bool) {
	var buildingID string
	err := a.Store.QueryRow(`SELECT building_id FROM inertia_floors WHERE id = ?`, floorID).Scan(&buildingID)
	if err != nil {
		return "", false
	}
	return buildingID, true
}

type helmertResult struct {
	Scale       float64
	RotationDeg float64
	Tx          float64
	Ty          float64
}

func compute2PointHelmert(p1PxX, p1PxY, p1WX, p1WY, p2PxX, p2PxY, p2WX, p2WY float64) (helmertResult, error) {
	if !areFinite(p1PxX, p1PxY, p1WX, p1WY, p2PxX, p2PxY, p2WX, p2WY) {
		return helmertResult{}, fmt.Errorf("reference point coordinates must be finite")
	}
	dxPx := p2PxX - p1PxX
	dyPx := p2PxY - p1PxY
	distPx := math.Hypot(dxPx, dyPx)
	if distPx < 1.0 {
		return helmertResult{}, fmt.Errorf("pixel reference points P1 and P2 must be at least 1px apart")
	}
	dxW := p2WX - p1WX
	dyW := p2WY - p1WY
	distW := math.Hypot(dxW, dyW)
	if distW < 0.01 {
		return helmertResult{}, fmt.Errorf("world reference points P1 and P2 must be distinct")
	}

	scale := distW / distPx
	rotRad := math.Atan2(dyW, dxW) - math.Atan2(dyPx, dxPx)
	rotDeg := math.Mod(rotRad*180.0/math.Pi+360.0, 360.0)
	cosR := math.Cos(rotRad)
	sinR := math.Sin(rotRad)
	tx := p1WX - scale*(p1PxX*cosR-p1PxY*sinR)
	ty := p1WY - scale*(p1PxX*sinR+p1PxY*cosR)

	return helmertResult{
		Scale:       math.Round(scale*10000) / 10000,
		RotationDeg: math.Round(rotDeg*100) / 100,
		Tx:          math.Round(tx*1000) / 1000,
		Ty:          math.Round(ty*1000) / 1000,
	}, nil
}

func (a *API) UpdateHelmert(w http.ResponseWriter, r *http.Request) {
	floorID := chi.URLParam(r, "floorId")
	var req struct {
		RefP1PxX    float64 `json:"refP1PxX"`
		RefP1PxY    float64 `json:"refP1PxY"`
		RefP1WorldX float64 `json:"refP1WorldX"`
		RefP1WorldY float64 `json:"refP1WorldY"`
		RefP2PxX    float64 `json:"refP2PxX"`
		RefP2PxY    float64 `json:"refP2PxY"`
		RefP2WorldX float64 `json:"refP2WorldX"`
		RefP2WorldY float64 `json:"refP2WorldY"`
		AccuracyM   float64 `json:"helmertAccuracyM"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	hRes, err := compute2PointHelmert(
		req.RefP1PxX, req.RefP1PxY, req.RefP1WorldX, req.RefP1WorldY,
		req.RefP2PxX, req.RefP2PxY, req.RefP2WorldX, req.RefP2WorldY,
	)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	acc := req.AccuracyM
	if !areFinite(acc) || acc <= 0 {
		acc = math.Round((hRes.Scale*3.5)*100) / 100
		if acc < 0.05 {
			acc = 0.05
		}
	}
	now := time.Now().UTC().Format(time.RFC3339)
	res, err := a.Store.Exec(`
		UPDATE inertia_floors SET helmert_scale=?, helmert_rotation_deg=?, helmert_tx=?, helmert_ty=?, helmert_accuracy_m=?,
			ref_p1_px_x=?, ref_p1_px_y=?, ref_p1_world_x=?, ref_p1_world_y=?,
			ref_p2_px_x=?, ref_p2_px_y=?, ref_p2_world_x=?, ref_p2_world_y=?, updated_at=? WHERE id=?`,
		hRes.Scale, hRes.RotationDeg, hRes.Tx, hRes.Ty, acc,
		req.RefP1PxX, req.RefP1PxY, req.RefP1WorldX, req.RefP1WorldY,
		req.RefP2PxX, req.RefP2PxY, req.RefP2WorldX, req.RefP2WorldY, now, floorID,
	)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"floorId":            floorID,
		"helmertScale":       hRes.Scale,
		"helmertRotationDeg": hRes.RotationDeg,
		"helmertTx":          hRes.Tx,
		"helmertTy":          hRes.Ty,
		"helmertAccuracyM":   acc,
		"updatedAt":          now,
	})
}

func sniffCADMime(ext string, data []byte) (string, bool) {
	if len(data) == 0 {
		return "", false
	}
	switch ext {
	case ".png":
		if bytes.HasPrefix(data, []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}) {
			return "image/png", true
		}
		return "", false
	case ".jpg", ".jpeg":
		if bytes.HasPrefix(data, []byte{0xff, 0xd8, 0xff}) {
			return "image/jpeg", true
		}
		return "", false
	case ".svg":
		sample := strings.ToLower(string(data[:minInt(len(data), 2048)]))
		if strings.Contains(sample, "<svg") && !strings.Contains(sample, "<script") {
			return "image/svg+xml", true
		}
		return "", false
	case ".dxf":
		sample := strings.ToUpper(string(data[:minInt(len(data), 4096)]))
		if strings.Contains(sample, "SECTION") || strings.Contains(sample, "HEADER") || strings.Contains(sample, "ENTITIES") {
			return "application/dxf", true
		}
		return "", false
	default:
		return "", false
	}
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

func (a *API) UploadFloorCAD(w http.ResponseWriter, r *http.Request) {
	floorID := chi.URLParam(r, "floorId")
	if _, ok := a.ensureFloorExists(floorID); !ok {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	if err := r.ParseMultipartForm(12 << 20); err != nil {
		writeErr(w, http.StatusBadRequest, "failed to parse multipart CAD upload")
		return
	}
	file, hdr, err := r.FormFile("file")
	if err != nil {
		writeErr(w, http.StatusBadRequest, "missing multipart 'file'")
		return
	}
	defer file.Close()
	ext := strings.ToLower(filepath.Ext(hdr.Filename))
	switch ext {
	case ".svg", ".png", ".jpg", ".jpeg", ".dxf":
	default:
		writeErr(w, http.StatusBadRequest, "unsupported CAD file format")
		return
	}
	data, err := io.ReadAll(io.LimitReader(file, 10<<20))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "failed reading uploaded file")
		return
	}
	ct, ok := sniffCADMime(ext, data)
	if !ok {
		writeErr(w, http.StatusBadRequest, "uploaded CAD payload failed signature/content validation")
		return
	}
	key := fmt.Sprintf("cad/%s-%d%s", floorID, time.Now().UTC().Unix(), ext)
	if err := a.Storage.PutObject(r.Context(), key, data, ct); err != nil {
		writeErr(w, http.StatusInternalServerError, "failed persisting CAD asset")
		return
	}
	now := time.Now().UTC().Format(time.RFC3339)
	res, err := a.Store.Exec(`UPDATE inertia_floors SET cad_asset_key=?, cad_mime_type=?, updated_at=? WHERE id=?`, key, ct, now, floorID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{
		"floorId": floorID, "cadAssetKey": key, "cadAssetUrl": "/api/v1/assets/" + key, "mimeType": ct,
	})
}

func (a *API) ServeAsset(w http.ResponseWriter, r *http.Request) {
	key := chi.URLParam(r, "*")
	data, ct, err := a.Storage.GetObject(r.Context(), key)
	if err != nil {
		writeErr(w, http.StatusNotFound, "asset not found")
		return
	}
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if strings.Contains(ct, "svg") {
		w.Header().Set("Content-Security-Policy", "sandbox")
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "public, max-age=300")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}

func (a *API) CreateWall(w http.ResponseWriter, r *http.Request) {
	floorID := chi.URLParam(r, "floorId")
	if _, ok := a.ensureFloorExists(floorID); !ok {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	var req struct {
		Label           string           `json:"label"`
		Points          []models.Point2D `json:"points"`
		BufferM         float64          `json:"bufferM"`
		StrictAvoidance *bool            `json:"strictAvoidance"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || len(req.Points) < 3 {
		writeErr(w, http.StatusBadRequest, "wall polygon requires at least 3 points")
		return
	}
	for _, pt := range req.Points {
		if !areFinite(pt.X, pt.Y) {
			writeErr(w, http.StatusBadRequest, "wall points must contain finite coordinates")
			return
		}
	}
	buf := req.BufferM
	if !areFinite(buf) || buf <= 0 {
		buf = 0.4
	}
	strict := true
	if req.StrictAvoidance != nil {
		strict = *req.StrictAvoidance
	}
	strictInt := 0
	if strict {
		strictInt = 1
	}
	label := strings.TrimSpace(req.Label)
	if label == "" {
		label = "Wall"
	}
	now := time.Now().UTC().Format(time.RFC3339)
	wall := models.WallPolygon{
		ID: uuid.NewString(), FloorID: floorID, Label: label, Points: req.Points,
		BufferM: buf, StrictAvoidance: strict, UpdatedAt: now,
	}
	ptsBytes, _ := json.Marshal(wall.Points)
	if _, err := a.Store.Exec(
		`INSERT INTO inertia_wall_polygons (id, floor_id, label, points_json, buffer_m, strict_avoidance, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)`,
		wall.ID, wall.FloorID, wall.Label, string(ptsBytes), wall.BufferM, strictInt, now,
	); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, wall)
}

func (a *API) DeleteWall(w http.ResponseWriter, r *http.Request) {
	wallID := chi.URLParam(r, "wallId")
	res, err := a.Store.Exec(`DELETE FROM inertia_wall_polygons WHERE id = ?`, wallID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "wall not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"deleted": wallID})
}

func validNodeType(t string) bool {
	switch t {
	case "corridor", "room", "stairs", "elevator", "entrance":
		return true
	default:
		return false
	}
}

func validEdgeType(t string) bool {
	switch t {
	case "walkway", "stairs", "elevator":
		return true
	default:
		return false
	}
}

var bssidPattern = regexp.MustCompile(`^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$`)

func (a *API) CreateNode(w http.ResponseWriter, r *http.Request) {
	floorID := chi.URLParam(r, "floorId")
	floorBuildingID, ok := a.ensureFloorExists(floorID)
	if !ok {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	var req struct {
		Code           string  `json:"code"`
		Label          string  `json:"label"`
		NodeType       string  `json:"nodeType"`
		XM             float64 `json:"xM"`
		YM             float64 `json:"yM"`
		BaseCost       float64 `json:"baseCost"`
		ConnectorGroup string  `json:"connectorGroup"`
		ConnectToID    string  `json:"connectToNodeId"`
		BuildingID     string  `json:"buildingId"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if !areFinite(req.XM, req.YM) {
		writeErr(w, http.StatusBadRequest, "xM and yM must be finite numbers")
		return
	}
	if req.NodeType == "" {
		req.NodeType = "corridor"
	}
	if !validNodeType(req.NodeType) {
		writeErr(w, http.StatusBadRequest, "invalid nodeType")
		return
	}
	if !areFinite(req.BaseCost) || req.BaseCost <= 0 {
		req.BaseCost = 1.0
	}
	req.Code = strings.TrimSpace(req.Code)
	if req.Code == "" {
		req.Code = fmt.Sprintf("N-%d", time.Now().Unix()%1000)
	}
	req.Label = strings.TrimSpace(req.Label)
	if req.Label == "" {
		req.Label = "Corridor Node"
	}
	now := time.Now().UTC().Format(time.RFC3339)
	node := models.NavNode{
		ID: uuid.NewString(), FloorID: floorID, Code: req.Code, Label: req.Label, NodeType: req.NodeType,
		XM: math.Round(req.XM*100) / 100, YM: math.Round(req.YM*100) / 100, BaseCost: req.BaseCost,
		ConnectorGroup: strings.TrimSpace(req.ConnectorGroup), UpdatedAt: now,
	}
	if _, err := a.Store.Exec(
		`INSERT INTO inertia_nav_nodes (id, floor_id, code, label, node_type, x_m, y_m, base_cost, connector_group, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		node.ID, node.FloorID, node.Code, node.Label, node.NodeType, node.XM, node.YM, node.BaseCost, node.ConnectorGroup, now,
	); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	var createdEdge *models.NavEdge
	if connectID := strings.TrimSpace(req.ConnectToID); connectID != "" {
		var exists int
		if err := a.Store.QueryRow(`SELECT COUNT(*) FROM inertia_nav_nodes WHERE id = ?`, connectID).Scan(&exists); err == nil && exists > 0 {
			bID := strings.TrimSpace(req.BuildingID)
			if bID == "" {
				bID = floorBuildingID
			}
			edge := models.NavEdge{
				ID: uuid.NewString(), BuildingID: bID, FromNodeID: connectID, ToNodeID: node.ID,
				EdgeType: "walkway", CostWeight: 1.0, Bidirectional: true,
			}
			if _, err := a.Store.Exec(
				`INSERT INTO inertia_nav_edges (id, building_id, from_node_id, to_node_id, edge_type, cost_weight, bidirectional) VALUES (?, ?, ?, ?, ?, ?, 1)`,
				edge.ID, edge.BuildingID, edge.FromNodeID, edge.ToNodeID, edge.EdgeType, edge.CostWeight,
			); err == nil {
				createdEdge = &edge
			}
		}
	}
	writeJSON(w, http.StatusCreated, map[string]any{"node": node, "edge": createdEdge})
}

func (a *API) UpdateNode(w http.ResponseWriter, r *http.Request) {
	nodeID := chi.URLParam(r, "nodeId")
	var req struct {
		Code     string  `json:"code"`
		Label    string  `json:"label"`
		NodeType string  `json:"nodeType"`
		XM       float64 `json:"xM"`
		YM       float64 `json:"yM"`
		BaseCost float64 `json:"baseCost"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if !areFinite(req.XM, req.YM) {
		writeErr(w, http.StatusBadRequest, "xM and yM must be finite numbers")
		return
	}
	if strings.TrimSpace(req.Code) == "" || strings.TrimSpace(req.Label) == "" {
		writeErr(w, http.StatusBadRequest, "code and label are required")
		return
	}
	if !validNodeType(req.NodeType) {
		writeErr(w, http.StatusBadRequest, "invalid nodeType")
		return
	}
	if !areFinite(req.BaseCost) || req.BaseCost <= 0 {
		req.BaseCost = 1.0
	}
	now := time.Now().UTC().Format(time.RFC3339)
	res, err := a.Store.Exec(
		`UPDATE inertia_nav_nodes SET code=?, label=?, node_type=?, x_m=?, y_m=?, base_cost=?, updated_at=? WHERE id=?`,
		strings.TrimSpace(req.Code), strings.TrimSpace(req.Label), req.NodeType,
		math.Round(req.XM*100)/100, math.Round(req.YM*100)/100, req.BaseCost, now, nodeID,
	)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "node not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"id": nodeID, "updatedAt": now})
}

func (a *API) DeleteNode(w http.ResponseWriter, r *http.Request) {
	nodeID := chi.URLParam(r, "nodeId")
	_, _ = a.Store.Exec(`DELETE FROM inertia_nav_edges WHERE from_node_id = ? OR to_node_id = ?`, nodeID, nodeID)
	res, err := a.Store.Exec(`DELETE FROM inertia_nav_nodes WHERE id = ?`, nodeID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "node not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"deleted": nodeID})
}

func (a *API) CreateEdge(w http.ResponseWriter, r *http.Request) {
	buildingID := chi.URLParam(r, "id")
	var req struct {
		FromNodeID    string  `json:"fromNodeId"`
		ToNodeID      string  `json:"toNodeId"`
		EdgeType      string  `json:"edgeType"`
		CostWeight    float64 `json:"costWeight"`
		Bidirectional *bool   `json:"bidirectional"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.FromNodeID == "" || req.ToNodeID == "" || req.FromNodeID == req.ToNodeID {
		writeErr(w, http.StatusBadRequest, "valid distinct fromNodeId and toNodeId required")
		return
	}
	var nodeCount int
	if err := a.Store.QueryRow(
		`SELECT COUNT(*) FROM inertia_nav_nodes WHERE id IN (?, ?)`, req.FromNodeID, req.ToNodeID,
	).Scan(&nodeCount); err != nil || nodeCount != 2 {
		writeErr(w, http.StatusNotFound, "source or destination node not found")
		return
	}
	if req.EdgeType == "" {
		req.EdgeType = "walkway"
	}
	if !validEdgeType(req.EdgeType) {
		writeErr(w, http.StatusBadRequest, "invalid edgeType")
		return
	}
	if !areFinite(req.CostWeight) || req.CostWeight <= 0 {
		req.CostWeight = 1.0
	}
	bi := true
	if req.Bidirectional != nil {
		bi = *req.Bidirectional
	}
	biInt := 0
	if bi {
		biInt = 1
	}
	edge := models.NavEdge{
		ID: uuid.NewString(), BuildingID: buildingID, FromNodeID: req.FromNodeID, ToNodeID: req.ToNodeID,
		EdgeType: req.EdgeType, CostWeight: req.CostWeight, Bidirectional: bi,
	}
	if _, err := a.Store.Exec(
		`INSERT INTO inertia_nav_edges (id, building_id, from_node_id, to_node_id, edge_type, cost_weight, bidirectional) VALUES (?, ?, ?, ?, ?, ?, ?)`,
		edge.ID, edge.BuildingID, edge.FromNodeID, edge.ToNodeID, edge.EdgeType, edge.CostWeight, biInt,
	); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, edge)
}

func (a *API) DeleteEdge(w http.ResponseWriter, r *http.Request) {
	edgeID := chi.URLParam(r, "edgeId")
	res, err := a.Store.Exec(`DELETE FROM inertia_nav_edges WHERE id = ?`, edgeID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "edge not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"deleted": edgeID})
}

func (a *API) CreateAnchor(w http.ResponseWriter, r *http.Request) {
	floorID := chi.URLParam(r, "floorId")
	if _, ok := a.ensureFloorExists(floorID); !ok {
		writeErr(w, http.StatusNotFound, "floor not found")
		return
	}
	var req struct {
		Code       string  `json:"code"`
		Label      string  `json:"label"`
		AnchorType string  `json:"anchorType"`
		BSSID      string  `json:"bssid"`
		TxPowerDbm int     `json:"txPowerDbm"`
		XM         float64 `json:"xM"`
		YM         float64 `json:"yM"`
		HeadingDeg float64 `json:"headingDeg"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if !areFinite(req.XM, req.YM, req.HeadingDeg) {
		writeErr(w, http.StatusBadRequest, "anchor coordinates and heading must be finite")
		return
	}
	if req.AnchorType != "wifi" {
		req.AnchorType = "qr"
	}
	req.BSSID = strings.ToUpper(strings.TrimSpace(req.BSSID))
	if req.AnchorType == "wifi" && !bssidPattern.MatchString(req.BSSID) {
		writeErr(w, http.StatusBadRequest, "valid BSSID MAC address (XX:XX:XX:XX:XX:XX) is required for Wi-Fi anchors")
		return
	}
	req.Code = strings.TrimSpace(req.Code)
	if req.Code == "" {
		prefix := "QR"
		if req.AnchorType == "wifi" {
			prefix = "AP"
		}
		req.Code = fmt.Sprintf("%s-%d", prefix, time.Now().Unix()%1000)
	}
	req.Label = strings.TrimSpace(req.Label)
	if req.Label == "" {
		req.Label = req.Code
	}
	if req.AnchorType == "wifi" && req.TxPowerDbm == 0 {
		req.TxPowerDbm = -42
	}
	now := time.Now().UTC().Format(time.RFC3339)
	anch := models.Anchor{
		ID: uuid.NewString(), FloorID: floorID, Code: req.Code, Label: req.Label, AnchorType: req.AnchorType,
		BSSID: req.BSSID, TxPowerDbm: req.TxPowerDbm, XM: math.Round(req.XM*100) / 100, YM: math.Round(req.YM*100) / 100,
		HeadingDeg: math.Mod(math.Mod(req.HeadingDeg, 360.0)+360.0, 360.0), UpdatedAt: now,
	}
	if _, err := a.Store.Exec(
		`INSERT INTO inertia_anchors (id, floor_id, code, label, anchor_type, bssid, tx_power_dbm, x_m, y_m, heading_deg, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		anch.ID, anch.FloorID, anch.Code, anch.Label, anch.AnchorType, anch.BSSID, anch.TxPowerDbm, anch.XM, anch.YM, anch.HeadingDeg, now,
	); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, anch)
}

func (a *API) UpdateAnchor(w http.ResponseWriter, r *http.Request) {
	anchorID := chi.URLParam(r, "anchorId")
	var req struct {
		Code       string  `json:"code"`
		Label      string  `json:"label"`
		BSSID      string  `json:"bssid"`
		TxPowerDbm int     `json:"txPowerDbm"`
		XM         float64 `json:"xM"`
		YM         float64 `json:"yM"`
		HeadingDeg float64 `json:"headingDeg"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON")
		return
	}
	if !areFinite(req.XM, req.YM, req.HeadingDeg) {
		writeErr(w, http.StatusBadRequest, "anchor coordinates and heading must be finite")
		return
	}
	now := time.Now().UTC().Format(time.RFC3339)
	res, err := a.Store.Exec(
		`UPDATE inertia_anchors SET code=?, label=?, bssid=?, tx_power_dbm=?, x_m=?, y_m=?, heading_deg=?, updated_at=? WHERE id=?`,
		strings.TrimSpace(req.Code), strings.TrimSpace(req.Label), strings.ToUpper(strings.TrimSpace(req.BSSID)),
		req.TxPowerDbm, math.Round(req.XM*100)/100, math.Round(req.YM*100)/100, req.HeadingDeg, now, anchorID,
	)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "anchor not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"id": anchorID, "updatedAt": now})
}

func (a *API) DeleteAnchor(w http.ResponseWriter, r *http.Request) {
	anchorID := chi.URLParam(r, "anchorId")
	res, err := a.Store.Exec(`DELETE FROM inertia_anchors WHERE id = ?`, anchorID)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		writeErr(w, http.StatusNotFound, "anchor not found")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"deleted": anchorID})
}

func (a *API) ValidateGraph(w http.ResponseWriter, r *http.Request) {
	buildingID := chi.URLParam(r, "id")
	bundle, err := a.Store.GetBuildingBundle(buildingID)
	if err != nil {
		writeErr(w, http.StatusNotFound, "building not found")
		return
	}
	nodeMap := make(map[string]models.NavNode, len(bundle.Nodes))
	adj := make(map[string][]string, len(bundle.Nodes))
	for _, n := range bundle.Nodes {
		nodeMap[n.ID] = n
	}
	floorLevelByID := make(map[string]string, len(bundle.Floors))
	for _, f := range bundle.Floors {
		floorLevelByID[f.ID] = f.LevelCode
	}
	wallsByFloor := make(map[string][]models.WallPolygon)
	for _, wall := range bundle.Walls {
		wallsByFloor[wall.FloorID] = append(wallsByFloor[wall.FloorID], wall)
	}
	verticalCount := 0
	wallIntersections := make([]string, 0)
	for _, e := range bundle.Edges {
		adj[e.FromNodeID] = append(adj[e.FromNodeID], e.ToNodeID)
		if e.Bidirectional {
			adj[e.ToNodeID] = append(adj[e.ToNodeID], e.FromNodeID)
		}
		if e.EdgeType == "stairs" || e.EdgeType == "elevator" {
			verticalCount++
		}
		fromNode, ok1 := nodeMap[e.FromNodeID]
		toNode, ok2 := nodeMap[e.ToNodeID]
		if ok1 && ok2 && fromNode.FloorID == toNode.FloorID {
			p1 := models.Point2D{X: fromNode.XM, Y: fromNode.YM}
			p2 := models.Point2D{X: toNode.XM, Y: toNode.YM}
			for _, wall := range wallsByFloor[fromNode.FloorID] {
				if segmentIntersectsPolygon(p1, p2, wall.Points) {
					wallIntersections = append(wallIntersections, fmt.Sprintf("%s -> %s crosses %s", fromNode.Code, toNode.Code, wall.Label))
				}
			}
		}
	}
	visited := make(map[string]bool, len(bundle.Nodes))
	if len(bundle.Nodes) > 0 {
		queue := []string{bundle.Nodes[0].ID}
		visited[bundle.Nodes[0].ID] = true
		for len(queue) > 0 {
			curr := queue[0]
			queue = queue[1:]
			for _, nxt := range adj[curr] {
				if !visited[nxt] {
					visited[nxt] = true
					queue = append(queue, nxt)
				}
			}
		}
	}
	disconnected := make([]string, 0)
	floorSet := make(map[string]bool)
	for _, n := range bundle.Nodes {
		if !visited[n.ID] {
			disconnected = append(disconnected, n.Code)
		} else {
			floorSet[floorLevelByID[n.FloorID]] = true
		}
	}
	connectedFloors := make([]string, 0, len(floorSet))
	for fl := range floorSet {
		connectedFloors = append(connectedFloors, fl)
	}
	sort.Strings(connectedFloors)
	valid := len(disconnected) == 0 && len(wallIntersections) == 0 && len(bundle.Nodes) > 0
	msg := fmt.Sprintf("Multi-floor A* topology verified: %d nodes across %v, %d vertical shafts, 0 wall collisions.",
		len(bundle.Nodes), connectedFloors, verticalCount)
	if !valid {
		msg = fmt.Sprintf("Validation flagged %d disconnected nodes and %d wall-crossing edges.", len(disconnected), len(wallIntersections))
	}
	writeJSON(w, http.StatusOK, models.GraphValidationReport{
		Valid: valid, TotalNodes: len(bundle.Nodes), TotalEdges: len(bundle.Edges),
		ConnectedFloors: connectedFloors, DisconnectedNodes: disconnected,
		WallIntersections: wallIntersections, VerticalConnectors: verticalCount, Message: msg,
	})
}

func segmentIntersectsPolygon(a, b models.Point2D, poly []models.Point2D) bool {
	if len(poly) < 3 {
		return false
	}
	for i := 0; i < len(poly); i++ {
		if segmentsIntersect(a, b, poly[i], poly[(i+1)%len(poly)]) {
			return true
		}
	}
	return false
}

func segmentsIntersect(p1, p2, p3, p4 models.Point2D) bool {
	ccw := func(a, b, c models.Point2D) float64 {
		return (c.Y-a.Y)*(b.X-a.X) - (b.Y-a.Y)*(c.X-a.X)
	}
	d1, d2, d3, d4 := ccw(p1, p3, p4), ccw(p2, p3, p4), ccw(p1, p2, p3), ccw(p1, p2, p4)
	return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
}

func (a *API) ListFleetDevices(w http.ResponseWriter, r *http.Request) {
	devs := a.Hub.CurrentDevices()
	sort.Slice(devs, func(i, j int) bool {
		if devs[i].Status != devs[j].Status {
			return devs[i].Status == "transmitting"
		}
		return devs[i].DeviceCode < devs[j].DeviceCode
	})
	writeJSON(w, http.StatusOK, devs)
}

func (a *API) DeviceTelemetryHistory(w http.ResponseWriter, r *http.Request) {
	deviceCode := chi.URLParam(r, "deviceCode")
	rows, err := a.Store.Query(`
		SELECT t.id, t.device_id, t.floor_code, t.x_m, t.y_m, t.heading_deg, t.accuracy_m, t.confidence,
			t.imu_accel_rms, t.baro_hpa, t.wifi_rssi_json, t.recorded_at
		FROM inertia_telemetry_logs t INNER JOIN inertia_devices d ON d.id = t.device_id
		WHERE d.device_code = ? ORDER BY t.recorded_at DESC LIMIT 28`, deviceCode)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer rows.Close()
	pts := make([]models.TelemetryPoint, 0)
	for rows.Next() {
		var tp models.TelemetryPoint
		var rssiStr string
		if err := rows.Scan(&tp.ID, &tp.DeviceID, &tp.FloorCode, &tp.XM, &tp.YM, &tp.HeadingDeg, &tp.AccuracyM, &tp.Confidence, &tp.ImuAccelRms, &tp.BaroHpa, &rssiStr, &tp.RecordedAt); err == nil {
			_ = json.Unmarshal([]byte(rssiStr), &tp.WifiRssi)
			pts = append(pts, tp)
		}
	}
	for i, j := 0, len(pts)-1; i < j; i, j = i+1, j-1 {
		pts[i], pts[j] = pts[j], pts[i]
	}
	writeJSON(w, http.StatusOK, pts)
}

func (a *API) IngestTelemetryREST(w http.ResponseWriter, r *http.Request) {
	var payload models.TelemetryUplinkPayload
	if err := json.NewDecoder(r.Body).Decode(&payload); err != nil || strings.TrimSpace(payload.DeviceCode) == "" {
		writeErr(w, http.StatusBadRequest, "deviceCode and telemetry payload required")
		return
	}
	dev, err := a.Hub.IngestUplink(payload)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, dev)
}

func (a *API) ExportFleetCSV(w http.ResponseWriter, r *http.Request) {
	devs := a.Hub.CurrentDevices()
	sort.Slice(devs, func(i, j int) bool { return devs[i].DeviceCode < devs[j].DeviceCode })
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", `attachment; filename="inertia-ips-fleet-telemetry.csv"`)
	cw := csv.NewWriter(w)
	_ = cw.Write([]string{"DeviceCode", "DisplayName", "HardwareModel", "Floor", "Mode", "X_m", "Y_m", "HeadingDeg", "AccuracyM", "ConfidencePct", "BaroHpa", "BatteryPct", "Status", "LastSeenAt"})
	for _, d := range devs {
		_ = cw.Write([]string{
			d.DeviceCode, d.DisplayName, d.HardwareModel, d.FloorCode, d.Mode,
			fmt.Sprintf("%.2f", d.XM), fmt.Sprintf("%.2f", d.YM), fmt.Sprintf("%.1f", d.HeadingDeg),
			fmt.Sprintf("%.2f", d.AccuracyM), fmt.Sprintf("%.1f", d.ParticleConfidence),
			fmt.Sprintf("%.2f", d.BaroHpa), fmt.Sprintf("%d", d.BatteryPct), d.Status, d.LastSeenAt,
		})
	}
	cw.Flush()
}
