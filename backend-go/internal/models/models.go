package models

type User struct {
	ID        string `json:"id"`
	Email     string `json:"email"`
	FullName  string `json:"fullName"`
	Role      string `json:"role"`
	AvatarURL string `json:"avatarUrl"`
	CreatedAt string `json:"createdAt"`
}

type AuthResponse struct {
	AccessToken  string `json:"accessToken"`
	RefreshToken string `json:"refreshToken"`
	ExpiresInSec int64  `json:"expiresInSec"`
	User         User   `json:"user"`
}

type Building struct {
	ID          string  `json:"id"`
	Name        string  `json:"name"`
	Code        string  `json:"code"`
	OriginLat   float64 `json:"originLat"`
	OriginLng   float64 `json:"originLng"`
	RotationDeg float64 `json:"rotationDeg"`
	CreatedAt   string  `json:"createdAt"`
	UpdatedAt   string  `json:"updatedAt"`
}

type Floor struct {
	ID                  string  `json:"id"`
	BuildingID          string  `json:"buildingId"`
	LevelCode           string  `json:"levelCode"`
	Name                string  `json:"name"`
	ElevationM          float64 `json:"elevationM"`
	HeightM             float64 `json:"heightM"`
	BaselinePressureHpa float64 `json:"baselinePressureHpa"`
	CadAssetKey         string  `json:"cadAssetKey"`
	CadAssetURL         string  `json:"cadAssetUrl"`
	CadMimeType         string  `json:"cadMimeType"`
	CadWidthPx          int     `json:"cadWidthPx"`
	CadHeightPx         int     `json:"cadHeightPx"`
	HelmertScale        float64 `json:"helmertScale"`
	HelmertRotationDeg  float64 `json:"helmertRotationDeg"`
	HelmertTx           float64 `json:"helmertTx"`
	HelmertTy           float64 `json:"helmertTy"`
	HelmertAccuracyM    float64 `json:"helmertAccuracyM"`
	RefP1PxX            float64 `json:"refP1PxX"`
	RefP1PxY            float64 `json:"refP1PxY"`
	RefP1WorldX         float64 `json:"refP1WorldX"`
	RefP1WorldY         float64 `json:"refP1WorldY"`
	RefP2PxX            float64 `json:"refP2PxX"`
	RefP2PxY            float64 `json:"refP2PxY"`
	RefP2WorldX         float64 `json:"refP2WorldX"`
	RefP2WorldY         float64 `json:"refP2WorldY"`
	UpdatedAt           string  `json:"updatedAt"`
}

type Point2D struct {
	X float64 `json:"x"`
	Y float64 `json:"y"`
}

type WallPolygon struct {
	ID              string    `json:"id"`
	FloorID         string    `json:"floorId"`
	Label           string    `json:"label"`
	Points          []Point2D `json:"points"`
	BufferM         float64   `json:"bufferM"`
	StrictAvoidance bool      `json:"strictAvoidance"`
	UpdatedAt       string    `json:"updatedAt"`
}

type NavNode struct {
	ID             string  `json:"id"`
	FloorID        string  `json:"floorId"`
	Code           string  `json:"code"`
	Label          string  `json:"label"`
	NodeType       string  `json:"nodeType"`
	XM             float64 `json:"xM"`
	YM             float64 `json:"yM"`
	BaseCost       float64 `json:"baseCost"`
	ConnectorGroup string  `json:"connectorGroup"`
	UpdatedAt      string  `json:"updatedAt"`
}

type NavEdge struct {
	ID            string  `json:"id"`
	BuildingID    string  `json:"buildingId"`
	FromNodeID    string  `json:"fromNodeId"`
	ToNodeID      string  `json:"toNodeId"`
	EdgeType      string  `json:"edgeType"`
	CostWeight    float64 `json:"costWeight"`
	Bidirectional bool    `json:"bidirectional"`
}

type Anchor struct {
	ID         string  `json:"id"`
	FloorID    string  `json:"floorId"`
	Code       string  `json:"code"`
	Label      string  `json:"label"`
	AnchorType string  `json:"anchorType"`
	BSSID      string  `json:"bssid"`
	TxPowerDbm int     `json:"txPowerDbm"`
	XM         float64 `json:"xM"`
	YM         float64 `json:"yM"`
	HeadingDeg float64 `json:"headingDeg"`
	UpdatedAt  string  `json:"updatedAt"`
}

type Device struct {
	ID                 string    `json:"id"`
	DeviceCode         string    `json:"deviceCode"`
	DisplayName        string    `json:"displayName"`
	OwnerUserID        string    `json:"ownerUserId"`
	HardwareModel      string    `json:"hardwareModel"`
	FloorCode          string    `json:"floorCode"`
	Mode               string    `json:"mode"`
	XM                 float64   `json:"xM"`
	YM                 float64   `json:"yM"`
	HeadingDeg         float64   `json:"headingDeg"`
	AccuracyM          float64   `json:"accuracyM"`
	ParticleConfidence float64   `json:"particleConfidence"`
	WeinbergK          float64   `json:"weinbergK"`
	StepLengthM        float64   `json:"stepLengthM"`
	BaroHpa            float64   `json:"baroHpa"`
	BatteryPct         int       `json:"batteryPct"`
	ImuHz              int       `json:"imuHz"`
	WifiApCount        int       `json:"wifiApCount"`
	GnssState          string    `json:"gnssState"`
	Status             string    `json:"status"`
	LastSeenAt         string    `json:"lastSeenAt"`
	Particles          []Point2D `json:"particles,omitempty"`
}

type TelemetryPoint struct {
	ID          string             `json:"id"`
	DeviceID    string             `json:"deviceId"`
	FloorCode   string             `json:"floorCode"`
	XM          float64            `json:"xM"`
	YM          float64            `json:"yM"`
	HeadingDeg  float64            `json:"headingDeg"`
	AccuracyM   float64            `json:"accuracyM"`
	Confidence  float64            `json:"confidence"`
	ImuAccelRms float64            `json:"imuAccelRms"`
	BaroHpa     float64            `json:"baroHpa"`
	WifiRssi    map[string]float64 `json:"wifiRssi"`
	RecordedAt  string             `json:"recordedAt"`
}

type BuildingBundle struct {
	BundleVersion int           `json:"bundleVersion"`
	GeneratedAt   string        `json:"generatedAt"`
	Building      Building      `json:"building"`
	Floors        []Floor       `json:"floors"`
	Walls         []WallPolygon `json:"walls"`
	Nodes         []NavNode     `json:"nodes"`
	Edges         []NavEdge     `json:"edges"`
	Anchors       []Anchor      `json:"anchors"`
	StorageKey    string        `json:"storageKey,omitempty"`
}

type BundleSnapshot struct {
	ID          string `json:"id"`
	BuildingID  string `json:"buildingId"`
	Version     int    `json:"version"`
	StorageKey  string `json:"storageKey"`
	NodeCount   int    `json:"nodeCount"`
	EdgeCount   int    `json:"edgeCount"`
	WallCount   int    `json:"wallCount"`
	AnchorCount int    `json:"anchorCount"`
	CreatedBy   string `json:"createdBy"`
	CreatedAt   string `json:"createdAt"`
}

type GraphValidationReport struct {
	Valid              bool     `json:"valid"`
	TotalNodes         int      `json:"totalNodes"`
	TotalEdges         int      `json:"totalEdges"`
	ConnectedFloors    []string `json:"connectedFloors"`
	DisconnectedNodes  []string `json:"disconnectedNodes"`
	WallIntersections  []string `json:"wallIntersections"`
	VerticalConnectors int      `json:"verticalConnectors"`
	Message            string   `json:"message"`
}

type FleetKPI struct {
	ActiveUnits           int     `json:"activeUnits"`
	TotalUnits            int     `json:"totalUnits"`
	IdleUnits             int     `json:"idleUnits"`
	AvgParticleConfidence float64 `json:"avgParticleConfidence"`
	QrWifiRelocks1h       int     `json:"qrWifiRelocks1h"`
	MeanDriftErrorM       float64 `json:"meanDriftErrorM"`
}

type TelemetryTickMessage struct {
	Type      string   `json:"type"`
	Timestamp string   `json:"timestamp"`
	KPI       FleetKPI `json:"kpi"`
	Devices   []Device `json:"devices"`
}

type TelemetryUplinkPayload struct {
	Type               string             `json:"type"`
	DeviceCode         string             `json:"deviceCode"`
	HardwareModel      string             `json:"hardwareModel,omitempty"`
	FloorCode          string             `json:"floorCode"`
	Mode               string             `json:"mode"`
	XM                 float64            `json:"xM"`
	YM                 float64            `json:"yM"`
	HeadingDeg         float64            `json:"headingDeg"`
	AccuracyM          float64            `json:"accuracyM"`
	ParticleConfidence float64            `json:"particleConfidence"`
	WeinbergK          float64            `json:"weinbergK"`
	StepLengthM        float64            `json:"stepLengthM"`
	BaroHpa            float64            `json:"baroHpa"`
	ImuAccelRms        float64            `json:"imuAccelRms"`
	WifiApCount        int                `json:"wifiApCount"`
	WifiRssi           map[string]float64 `json:"wifiRssi"`
	GnssState          string             `json:"gnssState"`
	BatteryPct         *int               `json:"batteryPct"`
	QrRelockCode       string             `json:"qrRelockCode,omitempty"`
	Particles          []Point2D          `json:"particles,omitempty"`
}

type TelemetryMetrics struct {
	HTTPRequests      int64   `json:"httpRequests"`
	HTTP5xx           int64   `json:"http5xx"`
	AuthFailures      int64   `json:"authFailures"`
	TelemetryUplinks  int64   `json:"telemetryUplinks"`
	ActiveWSClients   int     `json:"activeWsClients"`
	AvgLatencyMs      float64 `json:"avgLatencyMs"`
	UptimeSec         int64   `json:"uptimeSec"`
}

type SystemStatus struct {
	Service         string           `json:"service"`
	DBDialect       string           `json:"dbDialect"`
	DBHost          string           `json:"dbHost"`
	DBName          string           `json:"dbName"`
	RustFSEndpoint  string           `json:"rustfsEndpoint"`
	RustFSRegion    string           `json:"rustfsRegion"`
	RustFSBucket    string           `json:"rustfsBucket"`
	RustFSS3Active  bool             `json:"rustfsS3Active"`
	GMapsConfigured bool             `json:"gmapsConfigured"`
	Metrics         TelemetryMetrics `json:"metrics"`
}
