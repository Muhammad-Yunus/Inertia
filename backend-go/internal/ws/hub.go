package ws

import (
	"encoding/json"
	"errors"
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
	hub       *Hub
	conn      *websocket.Conn
	send      chan []byte
	done      chan struct{}
	closeOnce sync.Once
	claims    *auth.Claims
}

func (c *Client) closeDone() {
	c.closeOnce.Do(func() {
		close(c.done)
	})
}

type Hub struct {
	store     *db.Store
	authSvc   *auth.Service
	collector *middleware.TelemetryCollector
	mu        sync.RWMutex
	clients   map[*Client]bool
	dirtyCh   chan struct{}
	upgrader  websocket.Upgrader
}

func NewHub(store *db.Store, authSvc *auth.Service, tc *middleware.TelemetryCollector) *Hub {
	return &Hub{
		store:     store,
		authSvc:   authSvc,
		collector: tc,
		clients:   make(map[*Client]bool),
		dirtyCh:   make(chan struct{}, 1),
		upgrader: websocket.Upgrader{
			ReadBufferSize:  4096,
			WriteBufferSize: 8192,
			CheckOrigin:     validateWSOrigin,
		},
	}
}

func validateWSOrigin(r *http.Request) bool {
	origin := strings.TrimRight(strings.TrimSpace(r.Header.Get("Origin")), "/")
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
	appURL := strings.TrimRight(strings.TrimSpace(os.Getenv("APP_URL")), "/")
	if appURL != "" && origin == appURL {
		return true
	}
	allowed := strings.TrimSpace(os.Getenv("CORS_ALLOWED_ORIGINS"))
	for _, entry := range strings.Split(allowed, ",") {
		if o := strings.TrimRight(strings.TrimSpace(entry), "/"); o != "" && origin == o {
			return true
		}
	}
	return false
}

// Start broadcasts real database state every 500ms or when coalesced uplinks arrive whenever clients are connected.
// Zero synthetic position drift or random sensor telemetry is ever generated.
func (h *Hub) Start() {
	ticker := time.NewTicker(500 * time.Millisecond)
	go func() {
		for {
			select {
			case <-ticker.C:
			case <-h.dirtyCh:
			}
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

func (h *Hub) triggerBroadcast() {
	select {
	case h.dirtyCh <- struct{}{}:
	default:
	}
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
		case <-c.done:
		default:
		}
	}
	h.mu.RUnlock()
}

// IngestUplink validates and persists real telemetry received from Android/client uplinks.
func (h *Hub) IngestUplink(p models.TelemetryUplinkPayload) (*models.Device, error) {
	devCode := strings.TrimSpace(p.DeviceCode)
	if devCode == "" || len(devCode) > 64 {
		return nil, errors.New("valid deviceCode (1..64 chars) is required")
	}
	if !allFinite(p.XM, p.YM, p.HeadingDeg, p.AccuracyM, p.ParticleConfidence, p.WeinbergK, p.StepLengthM, p.BaroHpa, p.ImuAccelRms) {
		return nil, errors.New("non-finite telemetry numeric value rejected")
	}
	if math.Abs(p.XM) > 1e6 || math.Abs(p.YM) > 1e6 {
		return nil, errors.New("telemetry coordinates out of valid range")
	}
	if len(p.Particles) > 160 {
		p.Particles = p.Particles[:160]
	}
	for _, pt := range p.Particles {
		if !allFinite(pt.X, pt.Y) {
			return nil, errors.New("non-finite particle coordinates rejected")
		}
	}
	if len(p.WifiRssi) > 0 {
		boundedRssi := make(map[string]float64, minHubInt(len(p.WifiRssi), 64))
		for k, v := range p.WifiRssi {
			if !allFinite(v) {
				return nil, errors.New("non-finite Wi-Fi RSSI rejected")
			}
			if len(boundedRssi) < 64 {
				boundedRssi[k] = v
			}
		}
		p.WifiRssi = boundedRssi
	}

	heading := math.Mod(math.Mod(p.HeadingDeg, 360.0)+360.0, 360.0)
	hwModel := strings.TrimSpace(p.HardwareModel)
	if len(hwModel) > 96 {
		hwModel = hwModel[:96]
	}
	batProvided := p.BatteryPct != nil
	bat := 100
	if p.BatteryPct != nil {
		bat = *p.BatteryPct
		if bat > 100 {
			bat = 100
		} else if bat < 0 {
			bat = 0
		}
	}
	conf := p.ParticleConfidence
	if conf > 100 {
		conf = 100
	}

	nowStr := time.Now().UTC().Format(time.RFC3339Nano)

	var existingID string
	err := h.store.QueryRow(`SELECT id FROM inertia_devices WHERE device_code = ?`, devCode).Scan(&existingID)
	if err != nil {
		existingID = uuid.NewString()
		_, insErr := h.store.Exec(`
			INSERT INTO inertia_devices (
				id, device_code, display_name, owner_user_id, hardware_model, floor_code, mode,
				x_m, y_m, heading_deg, accuracy_m, particle_confidence, weinberg_k, step_length_m,
				baro_hpa, battery_pct, imu_hz, wifi_ap_count, gnss_state, status, last_seen_at
			) VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 50, ?, ?, 'transmitting', ?)`,
			existingID, devCode, devCode, nonEmpty(hwModel, "Android IPS Unit"),
			nonEmpty(p.FloorCode, "2F"), nonEmpty(p.Mode, "PDR+PF"),
			p.XM, p.YM, heading,
			posOr(p.AccuracyM, 0.85), posOr(conf, 94.0),
			posOr(p.WeinbergK, 0.48), posOr(p.StepLengthM, 0.68),
			posOr(p.BaroHpa, 1012.4), bat,
			maxInt(p.WifiApCount, len(p.WifiRssi)), nonEmpty(p.GnssState, "Standby"),
			nowStr,
		)
		if insErr != nil {
			return nil, insErr
		}
	} else {
		batFlag := 0
		if batProvided {
			batFlag = 1
		}
		_, updErr := h.store.Exec(`
			UPDATE inertia_devices SET
				hardware_model = COALESCE(NULLIF(?, ''), hardware_model),
				floor_code = COALESCE(NULLIF(?, ''), floor_code),
				mode = COALESCE(NULLIF(?, ''), mode),
				x_m = ?, y_m = ?, heading_deg = ?,
				accuracy_m = CASE WHEN ? > 0 THEN ? ELSE accuracy_m END,
				particle_confidence = CASE WHEN ? > 0 THEN ? ELSE particle_confidence END,
				weinberg_k = CASE WHEN ? > 0 THEN ? ELSE weinberg_k END,
				step_length_m = CASE WHEN ? > 0 THEN ? ELSE step_length_m END,
				baro_hpa = CASE WHEN ? > 0 THEN ? ELSE baro_hpa END,
				wifi_ap_count = ?,
				gnss_state = COALESCE(NULLIF(?, ''), gnss_state),
				battery_pct = CASE WHEN ? = 1 THEN ? ELSE battery_pct END,
				status = 'transmitting',
				last_seen_at = ?
			WHERE id = ?`,
			hwModel, p.FloorCode, p.Mode, p.XM, p.YM, heading,
			p.AccuracyM, p.AccuracyM,
			conf, conf,
			p.WeinbergK, p.WeinbergK,
			p.StepLengthM, p.StepLengthM,
			p.BaroHpa, p.BaroHpa,
			maxInt(p.WifiApCount, len(p.WifiRssi)),
			p.GnssState,
			batFlag, bat,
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
		p.XM, p.YM, heading,
		posOr(p.AccuracyM, 0.85), posOr(conf, 94.0),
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

	h.triggerBroadcast()
	return &dev, nil
}

func allFinite(vals ...float64) bool {
	for _, v := range vals {
		if math.IsNaN(v) || math.IsInf(v, 0) {
			return false
		}
	}
	return true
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
	token := auth.ExtractWebSocketToken(r)
	claims, err := h.authSvc.ParseAccessToken(token)
	if err != nil {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.WriteHeader(http.StatusUnauthorized)
		_, _ = w.Write([]byte(`{"error":"websocket authentication required"}`))
		return
	}
	conn, err := h.upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	client := &Client{hub: h, conn: conn, send: make(chan []byte, 32), done: make(chan struct{}), claims: claims}
	h.mu.Lock()
	h.clients[client] = true
	cnt := len(h.clients)
	h.mu.Unlock()
	if h.collector != nil {
		h.collector.SetActiveWSClients(cnt)
	}

	go client.writePump()
	go client.readPump()
	h.triggerBroadcast()
}

func (c *Client) readPump() {
	defer func() {
		c.closeDone()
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
		if err := json.Unmarshal(msg, &uplink); err == nil && uplink.Type == "telemetry_uplink" && strings.TrimSpace(uplink.DeviceCode) != "" {
			if _, err := c.hub.IngestUplink(uplink); err != nil {
				log.Printf("[WS Hub] Rejected invalid uplink from %s: %v", c.claims.Email, err)
			}
		}
	}
}

func (c *Client) writePump() {
	pingTicker := time.NewTicker(25 * time.Second)
	defer func() {
		pingTicker.Stop()
		c.closeDone()
		_ = c.conn.Close()
	}()
	for {
		select {
		case <-c.done:
			return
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

func minHubInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}
