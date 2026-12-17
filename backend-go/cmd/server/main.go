package main

import (
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/db"
	"inertia-ips/backend/internal/handlers"
	ipsmw "inertia-ips/backend/internal/middleware"
	"inertia-ips/backend/internal/storage"
	"inertia-ips/backend/internal/ws"

	"github.com/go-chi/chi/v5"
	"github.com/go-chi/chi/v5/middleware"
)

func main() {
	port := strings.TrimSpace(os.Getenv("IPS_PORT"))
	if port == "" {
		port = strings.TrimSpace(os.Getenv("PORT"))
	}
	if port == "" || port == "8080" || port == "3000" {
		port = "18080"
	}

	baseDir := resolveBackendDir()
	dbPath := strings.TrimSpace(os.Getenv("DB_PATH"))
	if dbPath == "" {
		dbPath = filepath.Join(baseDir, "data", "inertia_ips.db")
	}

	migrationPath := filepath.Join(baseDir, "migrations", "0001_initial.sql")
	migBytes, err := os.ReadFile(migrationPath)
	if err != nil {
		log.Fatalf("failed reading migration %s: %v", migrationPath, err)
	}

	rustfs := storage.NewRustFSStore(filepath.Join(baseDir, "storage", "rustfs-bucket"))
	store, err := db.OpenAndMigrate(dbPath, string(migBytes), rustfs)
	if err != nil {
		log.Fatalf("failed initializing database store: %v", err)
	}
	defer store.DB.Close()

	authSvc := auth.NewService()
	telemetryCollector := ipsmw.NewTelemetryCollector()
	hub := ws.NewHub(store, authSvc, telemetryCollector)
	hub.Start()

	api := &handlers.API{
		Store:     store,
		Auth:      authSvc,
		Storage:   rustfs,
		Hub:       hub,
		Collector: telemetryCollector,
	}

	r := chi.NewRouter()
	r.Use(middleware.RealIP)
	r.Use(middleware.Recoverer)
	r.Use(ipsmw.StructuredTelemetryMiddleware(telemetryCollector))
	r.Use(strictCORS)

	r.Get("/api/v1/health", api.Health)
	r.Get("/api/v1/assets/*", api.ServeAsset)

	r.Group(func(authPub chi.Router) {
		authPub.Use(ipsmw.AuthRateLimiter(30))
		authPub.Get("/api/v1/auth/bootstrap-status", api.BootstrapStatus)
		authPub.Post("/api/v1/auth/login", api.Login)
		authPub.Post("/api/v1/auth/register", api.Register)
		authPub.Post("/api/v1/auth/refresh", api.Refresh)
		authPub.Post("/api/v1/auth/logout", api.Logout)
	})

	r.Get("/ws/telemetry", hub.ServeWS)

	r.Group(func(pr chi.Router) {
		pr.Use(authSvc.RequireAuth)
		pr.Get("/api/v1/auth/me", api.Me)
		pr.Get("/api/v1/buildings", api.ListBuildings)
		pr.Get("/api/v1/buildings/{id}/bundle", api.GetBuildingBundle)
		pr.Get("/api/v1/buildings/{id}/snapshots", api.ListBundleSnapshots)
		pr.Get("/api/v1/fleet/devices", api.ListFleetDevices)
		pr.Get("/api/v1/fleet/devices/{deviceCode}/telemetry", api.DeviceTelemetryHistory)
		pr.Get("/api/v1/fleet/export.csv", api.ExportFleetCSV)
		pr.Post("/api/v1/fleet/telemetry", api.IngestTelemetryREST)

		pr.Group(func(op chi.Router) {
			op.Use(auth.RequireRole("admin", "operator"))
			op.Get("/api/v1/system/status", api.SystemStatus)
			op.Post("/api/v1/buildings", api.CreateBuilding)
			op.Put("/api/v1/buildings/{id}", api.UpdateBuilding)
			op.Post("/api/v1/buildings/{id}/floors", api.CreateFloor)
			op.Put("/api/v1/buildings/{id}/floors/{floorId}", api.UpdateFloor)
			op.Delete("/api/v1/buildings/{id}/floors/{floorId}", api.DeleteFloor)
			op.Put("/api/v1/buildings/{id}/floors/{floorId}/helmert", api.UpdateHelmert)
			op.Post("/api/v1/buildings/{id}/floors/{floorId}/cad", api.UploadFloorCAD)
			op.Post("/api/v1/buildings/{id}/floors/{floorId}/extract-walls", api.ExtractFloorWalls)
			op.Post("/api/v1/buildings/{id}/validate-graph", api.ValidateGraph)
			op.Post("/api/v1/buildings/{id}/bundle", api.PublishBundleSnapshot)
			op.Post("/api/v1/floors/{floorId}/walls", api.CreateWall)
			op.Put("/api/v1/walls/{wallId}", api.UpdateWall)
			op.Delete("/api/v1/walls/{wallId}", api.DeleteWall)
			op.Post("/api/v1/floors/{floorId}/nodes", api.CreateNode)
			op.Put("/api/v1/nodes/{nodeId}", api.UpdateNode)
			op.Delete("/api/v1/nodes/{nodeId}", api.DeleteNode)
			op.Post("/api/v1/buildings/{id}/edges", api.CreateEdge)
			op.Put("/api/v1/edges/{edgeId}", api.UpdateEdge)
			op.Delete("/api/v1/edges/{edgeId}", api.DeleteEdge)
			op.Post("/api/v1/floors/{floorId}/anchors", api.CreateAnchor)
			op.Put("/api/v1/anchors/{anchorId}", api.UpdateAnchor)
			op.Delete("/api/v1/anchors/{anchorId}", api.DeleteAnchor)
		})
	})

	srv := &http.Server{Addr: ":" + port, Handler: r, ReadHeaderTimeout: 10 * time.Second}
	log.Printf("[Inertia IPS Go Backend] Listening on :%s (dialect=%s, db=%s, rustfs_s3=%v)", port, store.Dialect, store.DBName, rustfs.IsS3Active())
	if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("server failed: %v", err)
	}
}

func resolveBackendDir() string {
	for _, c := range []string{".", "backend-go"} {
		if _, err := os.Stat(filepath.Join(c, "migrations", "0001_initial.sql")); err == nil {
			abs, _ := filepath.Abs(c)
			return abs
		}
	}
	return "."
}

func strictCORS(next http.Handler) http.Handler {
	appURL := strings.TrimRight(strings.TrimSpace(os.Getenv("APP_URL")), "/")
	allowedCSV := strings.TrimSpace(os.Getenv("CORS_ALLOWED_ORIGINS"))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		origin := strings.TrimRight(strings.TrimSpace(r.Header.Get("Origin")), "/")
		allowed := false
		if origin != "" {
			if strings.HasPrefix(origin, "http://localhost:") ||
				strings.HasPrefix(origin, "http://127.0.0.1:") ||
				strings.HasPrefix(origin, "https://localhost:") ||
				(appURL != "" && origin == appURL) ||
				strings.HasSuffix(origin, ".run.app") {
				allowed = true
			}
			for _, item := range strings.Split(allowedCSV, ",") {
				if strings.TrimRight(strings.TrimSpace(item), "/") == origin {
					allowed = true
					break
				}
			}
		}
		if allowed {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Vary", "Origin")
			w.Header().Set("Access-Control-Allow-Credentials", "true")
			w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Request-ID")
			w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
		}
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}
