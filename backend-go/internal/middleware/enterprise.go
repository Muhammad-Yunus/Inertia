package middleware

import (
	"context"
	"encoding/json"
	"log"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"inertia-ips/backend/internal/auth"
	"inertia-ips/backend/internal/models"

	"github.com/google/uuid"
)

type ctxKey string

const requestIDKey ctxKey = "ips_request_id"

type TelemetryCollector struct {
	startedAt        time.Time
	httpRequests     atomic.Int64
	http5xx          atomic.Int64
	authFailures     atomic.Int64
	telemetryUplinks atomic.Int64
	totalLatencyUs   atomic.Int64
	wsActiveClients  atomic.Int64
}

func NewTelemetryCollector() *TelemetryCollector {
	return &TelemetryCollector{startedAt: time.Now().UTC()}
}

func (tc *TelemetryCollector) RecordTelemetryUplink() {
	tc.telemetryUplinks.Add(1)
}

func (tc *TelemetryCollector) SetActiveWSClients(n int) {
	tc.wsActiveClients.Store(int64(n))
}

func (tc *TelemetryCollector) Snapshot() models.TelemetryMetrics {
	reqs := tc.httpRequests.Load()
	avgMs := 0.0
	if reqs > 0 {
		avgMs = float64(tc.totalLatencyUs.Load()) / float64(reqs) / 1000.0
	}
	return models.TelemetryMetrics{
		HTTPRequests:     reqs,
		HTTP5xx:          tc.http5xx.Load(),
		AuthFailures:     tc.authFailures.Load(),
		TelemetryUplinks: tc.telemetryUplinks.Load(),
		ActiveWSClients:  int(tc.wsActiveClients.Load()),
		AvgLatencyMs:     float64(int(avgMs*100)) / 100,
		UptimeSec:        int64(time.Since(tc.startedAt).Seconds()),
	}
}

type statusRecorder struct {
	http.ResponseWriter
	status int
	bytes  int
}

func (sr *statusRecorder) WriteHeader(code int) {
	sr.status = code
	sr.ResponseWriter.WriteHeader(code)
}

func (sr *statusRecorder) Write(b []byte) (int, error) {
	if sr.status == 0 {
		sr.status = http.StatusOK
	}
	n, err := sr.ResponseWriter.Write(b)
	sr.bytes += n
	return n, err
}

// StructuredTelemetryMiddleware enforces RequestID correlation, security headers,
// structured JSON audit logs, and live request telemetry counters.
func StructuredTelemetryMiddleware(tc *TelemetryCollector) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			reqID := strings.TrimSpace(r.Header.Get("X-Request-ID"))
			if reqID == "" {
				reqID = uuid.NewString()
			}
			w.Header().Set("X-Request-ID", reqID)
			w.Header().Set("X-Content-Type-Options", "nosniff")
			w.Header().Set("Referrer-Policy", "strict-origin-when-cross-origin")
			w.Header().Set("Permissions-Policy", "camera=(self), geolocation=(self)")

			// WebSocket connections cannot be wrapped in statusRecorder safely without Hijacker forwarding.
			if strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
				ctx := context.WithValue(r.Context(), requestIDKey, reqID)
				next.ServeHTTP(w, r.WithContext(ctx))
				return
			}

			rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
			start := time.Now()
			ctx := context.WithValue(r.Context(), requestIDKey, reqID)
			next.ServeHTTP(rec, r.WithContext(ctx))

			durUs := time.Since(start).Microseconds()
			tc.httpRequests.Add(1)
			tc.totalLatencyUs.Add(durUs)
			if rec.status >= 500 {
				tc.http5xx.Add(1)
			}
			if rec.status == http.StatusUnauthorized || rec.status == http.StatusForbidden {
				tc.authFailures.Add(1)
			}

			userID := ""
			role := "anonymous"
			if claims, ok := auth.ClaimsFromContext(r.Context()); ok && claims != nil {
				userID = claims.UserID
				role = claims.Role
			}

			entry := map[string]any{
				"ts":        time.Now().UTC().Format(time.RFC3339),
				"requestId": reqID,
				"method":    r.Method,
				"path":      r.URL.Path,
				"status":    rec.status,
				"latencyMs": float64(durUs) / 1000.0,
				"bytes":     rec.bytes,
				"remoteIp":  extractClientIP(r),
				"userId":    userID,
				"role":      role,
			}
			if line, err := json.Marshal(entry); err == nil {
				log.Println(string(line))
			}
		})
	}
}

// AuthRateLimiter applies a per-IP sliding window limit on login/register endpoints.
func AuthRateLimiter(maxPerMinute int) func(http.Handler) http.Handler {
	var mu sync.Mutex
	buckets := make(map[string][]time.Time)

	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			ip := extractClientIP(r)
			now := time.Now()
			cutoff := now.Add(-1 * time.Minute)

			mu.Lock()
			if len(buckets) > 512 {
				for k, v := range buckets {
					if len(v) == 0 || !v[len(v)-1].After(cutoff) {
						delete(buckets, k)
					}
				}
			}
			hits := buckets[ip]
			kept := hits[:0]
			for _, ts := range hits {
				if ts.After(cutoff) {
					kept = append(kept, ts)
				}
			}
			if len(kept) >= maxPerMinute {
				buckets[ip] = kept
				mu.Unlock()
				w.Header().Set("Content-Type", "application/json")
				w.Header().Set("Retry-After", "60")
				w.WriteHeader(http.StatusTooManyRequests)
				_, _ = w.Write([]byte(`{"error":"rate limit exceeded, try again in 60s"}`))
				return
			}
			buckets[ip] = append(kept, now)
			mu.Unlock()

			next.ServeHTTP(w, r)
		})
	}
}

func extractClientIP(r *http.Request) string {
	if xff := strings.TrimSpace(r.Header.Get("X-Forwarded-For")); xff != "" {
		parts := strings.Split(xff, ",")
		return strings.TrimSpace(parts[0])
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err == nil && host != "" {
		return host
	}
	return r.RemoteAddr
}
