package ws

import (
	"encoding/json"
	"log"
	"math"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/db"
	"inertia-ips/backend/internal/middleware"
	"inertia-ips/backend/internal/models"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

type Client struct {
	hub    *Hub
	conn   *websocket.Conn
	send   chan []byte
	claims *auth.Claims
}

type Hub struct {
	store     *db.Store
	authSvc   *auth.Service
	collector *middleware.TelemetryCollector
	mu        sync.RWMutex
	clients   map[*Client]bool
	upgrader  websocket.Upgrader
}

func NewHub(store *db.Store, authSvc *auth.Service, tc *middleware.TelemetryCollector) *Hub {
	return &Hub{
		store:     store,
		authSvc:   authSvc,
		collector: tc,
		clients:   make(map[*Client]bool),
		upgrader: websocket.Upgrader{
			ReadBufferSize:  4096,
			WriteBufferSize: 8192,
			CheckOrigin:     validateWSOrigin,
		},
	}
}

func validateWSOrigin(r *http.Request) bool {
	origin := strings.TrimSpace(r.Header.Get("Origin"))
	if origin == "" {
		// Native Android OkHttp WebSocket clients do not send browser Origin headers
		return true
	}
	if strings.HasPrefix(origin, "http://localhost:") ||
		strings.HasPrefix(origin, "http://127.0.0.1:") ||
		strings.HasPrefix(origin, "https://localhost:") ||
		strings.HasSuffix(origin, ".run.app") {
		return true
	}
	appURL := strings.TrimSpace(os.Getenv("APP_URL"))
	if appURL != "" && origin == appURL {
		return true
	}
	allowed := strings.TrimSpace(os.Getenv("CORS_ALLOWED_ORIGINS"))
	for _, entry := range strings.Split(allowed, ",") {
		if o := strings.TrimSpace(entry); o != "" && origin == o {
			return true
		}
	}
	return false
}

// Start broadcasts real database state every 500ms whenever clients are connected.
// Zero synthetic position drift or random sensor telemetry is ever generated.
func (h *Hub) Start() {
	ticker := time.NewTicker(500 * time.Millisecond)
	go func() {
		for range ticker.C {
			h.mu.RLock()
			hasClients := len(h.clients) > 0
			h.mu.RUnlock()
			if !hasClients {
				continue
			}
			h.BroadcastSnapshot()
		}
	}()
}

func (h *Hub) BroadcastSnapshot() {
	devs, err := h.store.ListDevices()
	if err != nil {
		log.Printf("[WS Hub] DB read error: %v", err)
		return
	}
	kpi, err := h.store.ComputeFleetKPI()
	if err != nil {
		log.Printf("[WS Hub] KPI read error: %v", err)
		return
	}

	frame := models.TelemetryTickMessage{
		Type:      "fleet_tick",
		Timestamp: time.Now().UTC().Format(time.RFC3339Nano),
		KPI:       kpi,
		Devices:   devs,
	}
	payload, err := json.Marshal(frame)
	if err != nil {
		return
	}

	h.mu.RLock()
	for c := range h.clients {
		select {
		case c.send <- payload:
		default:
		}
	}
	h.mu.RUnlock()
}

// IngestUplink validates and persists real telemetry received from Android/client uplinks.
func (h *Hub) IngestUplink(p models.TelemetryUplinkPayload) (*models.Device, error) {
	nowStr := time.Now().UTC().Format(time.RFC3339Nano)

	var existingID string
	err := h.store.QueryRow(`SELECT id FROM inertia_devices WHERE device_code = ?`, p.DeviceCode).Scan(&existingID)
	if err != nil {
		existingID = uuid.NewString()
		_, insErr := h.store.Exec(`
			INSERT INTO inertia_devices (
				id, device_code, display_name, owner_user_id, hardware_model, floor_code, mode,
				x_m, y_m, heading_deg, accuracy_m, particle_confidence, weinberg_k, step_length_m,
				baro_hpa, battery_pct, imu_hz, wifi_ap_count, gnss_state, status, last_seen_at
			) VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 50, ?, ?, 'transmitting', ?)`,
			existingID, p.DeviceCode, p.DeviceCode, "Android IPS Unit",
			nonEmpty(p.FloorCode, "2F"), nonEmpty(p.Mode, "PDR+PF"),
			p.XM, p.YM, p.HeadingDeg,
			posOr(p.AccuracyM, 0.85), posOr(p.ParticleConfidence, 94.0),
			posOr(p.WeinbergK, 0.48), posOr(p.StepLengthM, 0.68),
			posOr(p.BaroHpa, 1012.4), maxInt(p.BatteryPct, 80),
			maxInt(p.WifiApCount, len(p.WifiRssi)), nonEmpty(p.GnssState, "Standby"),
			nowStr,
		)
		if insErr != nil {
			return nil, insErr
		}
	} else {
		_, updErr := h.store.Exec(`
			UPDATE inertia_devices SET
				floor_code = COALESCE(NULLIF(?, ''), floor_code),
				mode = COALESCE(NULLIF(?, ''), mode),
				x_m = ?, y_m = ?, heading_deg = ?,
				accuracy_m = CASE WHEN ? > 0 THEN ? ELSE accuracy_m END,
				particle_confidence = CASE WHEN ? > 0 THEN ? ELSE particle_confidence END,
				weinberg_k = CASE WHEN ? > 0 THEN ? ELSE weinberg_k END,
				step_length_m = CASE WHEN ? > 0 THEN ? ELSE step_length_m END,
				baro_hpa = CASE WHEN ? > 0 THEN ? ELSE baro_hpa END,
				wifi_ap_count = CASE WHEN ? > 0 THEN ? ELSE wifi_ap_count END,
				gnss_state = COALESCE(NULLIF(?, ''), gnss_state),
				battery_pct = CASE WHEN ? > 0 THEN ? ELSE battery_pct END,
				status = 'transmitting',
				last_seen_at = ?
			WHERE id = ?`,
			p.FloorCode, p.Mode, p.XM, p.YM, p.HeadingDeg,
			p.AccuracyM, p.AccuracyM,
			p.ParticleConfidence, p.ParticleConfidence,
			p.WeinbergK, p.WeinbergK,
			p.StepLengthM, p.StepLengthM,
			p.BaroHpa, p.BaroHpa,
			p.WifiApCount, p.WifiApCount,
			p.GnssState,
			p.BatteryPct, p.BatteryPct,
			nowStr, existingID,
		)
		if updErr != nil {
			return nil, updErr
		}
	}

	rssiMap := p.WifiRssi
	if rssiMap == nil {
		rssiMap = map[string]float64{}
	}
	rssiBytes, _ := json.Marshal(rssiMap)
	particles := p.Particles
	if particles == nil {
		particles = []models.Point2D{}
	}
	particlesBytes, _ := json.Marshal(particles)

	if _, err := h.store.Exec(`
		INSERT INTO inertia_telemetry_logs (
			id, device_id, floor_code, x_m, y_m, heading_deg, accuracy_m, confidence,
			imu_accel_rms, baro_hpa, wifi_rssi_json, qr_relock_code, particles_json, recorded_at
		) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		uuid.NewString(), existingID, nonEmpty(p.FloorCode, "2F"),
		p.XM, p.YM, p.HeadingDeg,
		posOr(p.AccuracyM, 0.85), posOr(p.ParticleConfidence, 94.0),
		math.Max(0, p.ImuAccelRms), posOr(p.BaroHpa, 1012.4),
		string(rssiBytes), strings.TrimSpace(p.QrRelockCode), string(particlesBytes), nowStr,
	); err != nil {
		return nil, err
	}

	if h.collector != nil {
		h.collector.RecordTelemetryUplink()
	}

	var dev models.Device
	err = h.store.QueryRow(`
		SELECT id, device_code, display_name, COALESCE(owner_user_id, ''), hardware_model, floor_code, mode,
			x_m, y_m, heading_deg, accuracy_m, particle_confidence, weinberg_k, step_length_m,
			baro_hpa, battery_pct, imu_hz, wifi_ap_count, gnss_state, status, last_seen_at
		FROM inertia_devices WHERE id = ?`, existingID).
		Scan(
			&dev.ID, &dev.DeviceCode, &dev.DisplayName, &dev.OwnerUserID, &dev.HardwareModel, &dev.FloorCode, &dev.Mode,
			&dev.XM, &dev.YM, &dev.HeadingDeg, &dev.AccuracyM, &dev.ParticleConfidence, &dev.WeinbergK, &dev.StepLengthM,
			&dev.BaroHpa, &dev.BatteryPct, &dev.ImuHz, &dev.WifiApCount, &dev.GnssState, &dev.Status, &dev.LastSeenAt,
		)
	if err != nil {
		return nil, err
	}
	dev.Particles = particles

	go h.BroadcastSnapshot()
	return &dev, nil
}

func (h *Hub) CurrentDevices() []models.Device {
	devs, err := h.store.ListDevices()
	if err != nil {
		return []models.Device{}
	}
	return devs
}

func (h *Hub) CurrentKPI() models.FleetKPI {
	kpi, err := h.store.ComputeFleetKPI()
	if err != nil {
		return models.FleetKPI{}
	}
	return kpi
}

func (h *Hub) ServeWS(w http.ResponseWriter, r *http.Request) {
	token := auth.ExtractBearer(r)
	claims, err := h.authSvc.ParseAccessToken(token)
	if err != nil {
		http.Error(w, `{"error":"websocket authentication required"}`, http.StatusUnauthorized)
		return
	}
	conn, err := h.upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	client := &Client{hub: h, conn: conn, send: make(chan []byte, 32), claims: claims}
	h.mu.Lock()
	h.clients[client] = true
	cnt := len(h.clients)
	h.mu.Unlock()
	if h.collector != nil {
		h.collector.SetActiveWSClients(cnt)
	}

	go client.writePump()
	go client.readPump()
	go h.BroadcastSnapshot()
}

func (c *Client) readPump() {
	defer func() {
		c.hub.mu.Lock()
		delete(c.hub.clients, c)
		cnt := len(c.hub.clients)
		c.hub.mu.Unlock()
		if c.hub.collector != nil {
			c.hub.collector.SetActiveWSClients(cnt)
		}
		_ = c.conn.Close()
	}()
	c.conn.SetReadLimit(65536)
	_ = c.conn.SetReadDeadline(time.Now().Add(60 * time.Second))
	c.conn.SetPongHandler(func(string) error {
		_ = c.conn.SetReadDeadline(time.Now().Add(60 * time.Second))
		return nil
	})
	for {
		_, msg, err := c.conn.ReadMessage()
		if err != nil {
			break
		}
		var uplink models.TelemetryUplinkPayload
		if err := json.Unmarshal(msg, &uplink); err == nil && uplink.Type == "telemetry_uplink" && uplink.DeviceCode != "" {
			_, _ = c.hub.IngestUplink(uplink)
		}
	}
}

func (c *Client) writePump() {
	pingTicker := time.NewTicker(25 * time.Second)
	defer func() {
		pingTicker.Stop()
		_ = c.conn.Close()
	}()
	for {
		select {
		case payload, ok := <-c.send:
			if !ok {
				return
			}
			_ = c.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
			if err := c.conn.WriteMessage(websocket.TextMessage, payload); err != nil {
				return
			}
		case <-pingTicker.C:
			_ = c.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
			if err := c.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}

func nonEmpty(v, fallback string) string {
	if s := strings.TrimSpace(v); s != "" {
		return s
	}
	return fallback
}

func posOr(v, fallback float64) float64 {
	if v > 0 {
		return v
	}
	return fallback
}

func maxInt(a, b int) int {
	if a > 0 {
		return a
	}
	return b
}
