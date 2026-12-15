package storage

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/config"
	"github.com/aws/aws-sdk-go-v2/credentials"
	"github.com/aws/aws-sdk-go-v2/service/s3"
)

type RustFSStore struct {
	bucket    string
	region    string
	endpoint  string
	localRoot string
	s3Client  *s3.Client
	s3Active  bool
}

func NewRustFSStore(localRoot string) *RustFSStore {
	bucket := envOr("RUSTFS_BUCKET", "ips-spatial-assets")
	region := envOr("RUSTFS_REGION", "us-east-1")
	endpoint := resolveRustFSEndpoint()
	accessKey := strings.TrimSpace(os.Getenv("RUSTFS_ACCESS_KEY"))
	secretKey := strings.TrimSpace(os.Getenv("RUSTFS_SECRET_KEY"))

	absRoot, err := filepath.Abs(localRoot)
	if err != nil {
		absRoot = localRoot
	}
	_ = os.MkdirAll(absRoot, 0o750)

	store := &RustFSStore{
		bucket:    bucket,
		region:    region,
		endpoint:  endpoint,
		localRoot: absRoot,
	}

	if endpoint != "" && accessKey != "" && secretKey != "" {
		directTr := http.DefaultTransport.(*http.Transport).Clone()
		directTr.Proxy = nil
		candidates := []*http.Transport{directTr, http.DefaultTransport.(*http.Transport).Clone()}

		var lastErr error
		for _, tr := range candidates {
			cfg, err := config.LoadDefaultConfig(
				context.Background(),
				config.WithRegion(region),
				config.WithCredentialsProvider(credentials.NewStaticCredentialsProvider(accessKey, secretKey, "")),
				config.WithHTTPClient(&http.Client{Transport: tr, Timeout: 4 * time.Second}),
			)
			if err != nil {
				lastErr = err
				continue
			}
			client := s3.NewFromConfig(cfg, func(o *s3.Options) {
				o.BaseEndpoint = aws.String(endpoint)
				o.UsePathStyle = true
			})
			ctx, cancel := context.WithTimeout(context.Background(), 2200*time.Millisecond)
			_, herr := client.HeadBucket(ctx, &s3.HeadBucketInput{Bucket: aws.String(bucket)})
			cancel()
			if herr == nil {
				store.s3Client = client
				store.s3Active = true
				log.Printf("[RustFS] Connected to S3 endpoint %s (region=%s bucket=%s)", endpoint, region, bucket)
				break
			}
			ctx2, cancel2 := context.WithTimeout(context.Background(), 2200*time.Millisecond)
			_, cerr := client.CreateBucket(ctx2, &s3.CreateBucketInput{Bucket: aws.String(bucket)})
			cancel2()
			if cerr == nil {
				store.s3Client = client
				store.s3Active = true
				log.Printf("[RustFS] Created & connected bucket %s at %s (region=%s)", bucket, endpoint, region)
				break
			}
			lastErr = cerr
		}
		if !store.s3Active {
			log.Printf("[RustFS] Endpoint %s unreachable (%v); falling back to confined local store %s", endpoint, lastErr, absRoot)
		}
	} else {
		log.Printf("[RustFS] Credentials/host not configured; using confined local store %s", absRoot)
	}

	return store
}

func resolveRustFSEndpoint() string {
	if ep := strings.TrimSpace(os.Getenv("RUSTFS_ENDPOINT")); ep != "" {
		return strings.TrimRight(ep, "/")
	}
	host := strings.TrimSpace(os.Getenv("RUSTFS_HOST"))
	if host == "" {
		return ""
	}
	if strings.HasPrefix(host, "http://") || strings.HasPrefix(host, "https://") {
		return strings.TrimRight(host, "/")
	}
	scheme := "http"
	if strings.EqualFold(strings.TrimSpace(os.Getenv("RUSTFS_USE_SSL")), "true") {
		scheme = "https"
	}
	port := envOr("RUSTFS_PORT", "9000")
	return fmt.Sprintf("%s://%s:%s", scheme, host, port)
}

func (s *RustFSStore) IsS3Active() bool   { return s.s3Active }
func (s *RustFSStore) BucketName() string { return s.bucket }
func (s *RustFSStore) Region() string     { return s.region }
func (s *RustFSStore) Endpoint() string   { return s.endpoint }

func (s *RustFSStore) PutObject(ctx context.Context, key string, data []byte, contentType string) error {
	cleanKey, targetPath, err := s.safeLocalPath(key)
	if err != nil {
		return err
	}

	if s.s3Active && s.s3Client != nil {
		if _, err := s.s3Client.PutObject(ctx, &s3.PutObjectInput{
			Bucket:      aws.String(s.bucket),
			Key:         aws.String(cleanKey),
			Body:        bytes.NewReader(data),
			ContentType: aws.String(contentType),
		}); err != nil {
			log.Printf("[RustFS] PutObject S3 warning for %s: %v", cleanKey, err)
			if strings.EqualFold(os.Getenv("RUSTFS_REQUIRED"), "true") {
				return err
			}
		}
	}

	if err := os.MkdirAll(filepath.Dir(targetPath), 0o750); err != nil {
		return err
	}
	return os.WriteFile(targetPath, data, 0o640)
}

func (s *RustFSStore) GetObject(ctx context.Context, key string) ([]byte, string, error) {
	cleanKey, targetPath, err := s.safeLocalPath(key)
	if err != nil {
		return nil, "", err
	}

	if s.s3Active && s.s3Client != nil {
		out, s3Err := s.s3Client.GetObject(ctx, &s3.GetObjectInput{
			Bucket: aws.String(s.bucket),
			Key:    aws.String(cleanKey),
		})
		if s3Err == nil {
			defer out.Body.Close()
			if body, rerr := io.ReadAll(out.Body); rerr == nil {
				ct := detectContentType(cleanKey)
				if out.ContentType != nil && *out.ContentType != "" {
					ct = *out.ContentType
				}
				return body, ct, nil
			}
		}
	}

	data, err := os.ReadFile(targetPath)
	if err != nil {
		return nil, "", err
	}
	return data, detectContentType(cleanKey), nil
}

func (s *RustFSStore) safeLocalPath(key string) (string, string, error) {
	trimmed := strings.TrimSpace(strings.TrimPrefix(key, "/"))
	if trimmed == "" || strings.Contains(trimmed, "\x00") {
		return "", "", errors.New("invalid object key")
	}
	cleaned := filepath.Clean(filepath.FromSlash(trimmed))
	if cleaned == "." || strings.HasPrefix(cleaned, "..") || filepath.IsAbs(cleaned) {
		return "", "", errors.New("path traversal rejected")
	}
	target := filepath.Join(s.localRoot, cleaned)
	rel, err := filepath.Rel(s.localRoot, target)
	if err != nil || strings.HasPrefix(rel, "..") {
		return "", "", errors.New("key escapes storage bucket")
	}
	return filepath.ToSlash(cleaned), target, nil
}

func detectContentType(key string) string {
	switch strings.ToLower(filepath.Ext(key)) {
	case ".svg":
		return "image/svg+xml"
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".json":
		return "application/json"
	case ".dxf":
		return "application/dxf"
	default:
		return "application/octet-stream"
	}
}

func envOr(k, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(k)); v != "" {
		return v
	}
	return fallback
}
