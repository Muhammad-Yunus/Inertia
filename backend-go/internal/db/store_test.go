package db

import (
	"strings"
	"testing"
)

func TestRebindPostgresPlaceholders(t *testing.T) {
	s := &Store{Dialect: "postgres"}
	in := `SELECT * FROM devices WHERE status = ? AND floor_code = ? AND label != 'a?b'`
	got := s.Rebind(in)
	want := `SELECT * FROM devices WHERE status = $1 AND floor_code = $2 AND label != 'a?b'`
	if got != want {
		t.Fatalf("got %q, want %q", got, want)
	}
}

func TestBuildPostgresDSNFromEnv(t *testing.T) {
	t.Setenv("DATABASE_URL", "")
	t.Setenv("DB_HOST", "pg.internal")
	t.Setenv("DB_PORT", "5433")
	t.Setenv("DB_NAME", "ips_prod")
	t.Setenv("DB_USER", "ips_svc")
	t.Setenv("DB_PASSWORD", "p@ss#word")
	t.Setenv("DB_SSLMODE", "require")

	dsn, host, name, err := buildPostgresDSN()
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if host != "pg.internal" || name != "ips_prod" {
		t.Fatalf("unexpected host/name: %s/%s", host, name)
	}
	if !strings.Contains(dsn, "sslmode=require") || !strings.Contains(dsn, "pg.internal:5433") {
		t.Fatalf("unexpected dsn: %s", dsn)
	}
}

func TestBuildPostgresDSNNormalizesBooleanSSLMode(t *testing.T) {
	t.Setenv("DATABASE_URL", "")
	t.Setenv("DB_HOST", "aws-1-ap-south-1.pooler.supabase.com")
	t.Setenv("DB_PORT", "5432")
	t.Setenv("DB_NAME", "postgres")
	t.Setenv("DB_USER", "postgres.demo")
	t.Setenv("DB_PASSWORD", "s3cr&t")
	t.Setenv("DB_SSLMODE", "true")

	dsn, _, _, err := buildPostgresDSN()
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if !strings.Contains(dsn, "sslmode=require") {
		t.Fatalf("expected sslmode=require, got %s", dsn)
	}
}
