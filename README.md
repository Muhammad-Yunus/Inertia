<div align="center">

# Inertia

**Enterprise Indoor Positioning, Multi-Floor Spatial Control Plane & AR Field Navigation Platform**

[![Go](https://img.shields.io/badge/Go-1.23+-00ADD8?style=for-the-badge&logo=go&logoColor=white)](https://go.dev/)
[![React](https://img.shields.io/badge/React-19_%2B_Fluent_UI_2-6B2D9E?style=for-the-badge&logo=react&logoColor=white)](https://react.dev/)
[![Kotlin](https://img.shields.io/badge/Android-Kotlin_%2B_Compose_%2B_ARCore_3D-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://developer.android.com/compose)
[![Three.js](https://img.shields.io/badge/3D_Spatial-Three.js-111827?style=for-the-badge&logo=threedotjs&logoColor=white)](https://threejs.org/)
[![Database](https://img.shields.io/badge/DB-SQLite_%7C_PostgreSQL-336791?style=for-the-badge&logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![RustFS](https://img.shields.io/badge/Object_Storage-RustFS_S3-EA580C?style=for-the-badge&logo=amazons3&logoColor=white)](https://rustfs.com/)
[![Google Maps](https://img.shields.io/badge/Maps-Google_Maps_SDK-4285F4?style=for-the-badge&logo=googlemaps&logoColor=white)](https://developers.google.com/maps)
[![CI](https://img.shields.io/badge/CI%2FCD-GitHub_Actions_APK_%26_AAB-2088FF?style=for-the-badge&logo=githubactions&logoColor=white)](.github/workflows/android-ci.yml)
[![Security](https://img.shields.io/badge/Auth-HS256_JWT_%2B_RBAC_%2B_bcrypt-0F766E?style=for-the-badge)](#apps-system-architecture)

<p>
  <a href="https://colab.research.google.com/github/Muhammad-Yunus/Inertia/blob/main/Inertia_Colab_Runtime.ipynb" target="_blank">
    <img src="https://colab.research.google.com/assets/colab-badge.svg" alt="Open In Colab" height="32" />
  </a>
</p>

</div>

<p align="center">
  <strong>Inertia</strong> unifies multi-building/multi-floor management, 2D CAD floor plan ingestion (SVG, ASCII DXF → SVG, PNG/JPEG) with automated 3D collision-wall extraction, 2-Point Helmert georeferencing, Three.js multi-floor CAD/wall/graph extrusion, real-time 500 ms WebSocket fleet particle-cloud telemetry, and offline-first Android ARCore 3D + CameraX fallback + 50 Hz IMU Pedestrian Dead Reckoning (PDR) around a single pure-Golang control plane backed by SQLite/PostgreSQL and RustFS S3 storage.
</p>

---

## Table of Contents

- [App Screenshots](#app-screenshots)
- [Capabilities Overview](#capabilities-overview)
- [Project Structure](#project-structure)
- [Apps System Architecture](#apps-system-architecture)
- [Tech Stack](#tech-stack)
- [How to Build](#how-to-build)
- [How to Deploy](#how-to-deploy)

---

## App Screenshots

### Web Control Plane (Fluent UI 2 · React 19 · Three.js · Google Maps)

| Map Studio — 2D CAD, Helmert & Multi-Floor Graph | Map Studio — 3D Multi-Floor Extrusion & CAD Projection |
| :---: | :---: |
| ![Map Studio 2D CAD Editor](docs/web-map-studio.png) | ![Map Studio 3D Multi-Floor Extrusion](docs/web-map-studio-3d.png) |

| Live Fleet — 500 ms Telemetry & Particle Clouds | Anchors & Wi-Fi — QR Fiducials & BSSID Fingerprints |
| :---: | :---: |
| ![Live Fleet Telemetry](docs/web-live-fleet.png) | ![Anchors and Wi-Fi Registry](docs/web-anchors-wifi.png) |

| Bundle Export — `building_bundle.json` & RustFS S3 |
| :---: |
| ![Offline Bundle Export & RustFS S3](docs/web-bundle-export.png) |

### Native Android Field App (Kotlin · Jetpack Compose · ARCore 3D · 50 Hz IMU)

> _Note: Web Control Plane screenshots above were captured live from the running React + Three.js + Go stack. Mobile screenshots below are Jetpack Compose-matched UI previews of the current `NavigationScreen` (ARCore 3D), `CalibrationScreen`, and `SettingsScreen` implementations; replace them anytime with on-device captures using `adb exec-out screencap -p`._

| ARCore 3D Walkthrough & 2D Map | Sensor Fusion & Weinberg K | Backend URL & Diagnostics |
| :---: | :---: | :---: |
| ![Android ARCore 3D Navigation](docs/mobile-ar-navigation.png) | ![Android Sensor Fusion Calibration](docs/mobile-sensor-calibration.png) | ![Android Backend Settings and Diagnostics](docs/mobile-backend-settings.png) |

---

## Capabilities Overview

- **Multi-Building & Multi-Floor CRUD**: Create/edit buildings with WGS-84 origin & orientation, and add/edit/remove floor levels with true elevation (`elevationM`), ceiling height (`heightM`), and ISA barometric baseline (`baselinePressureHpa`).
- **2D CAD Ingestion & Auto-Extrusion**: Upload `.svg`, `.dxf` (ASCII DXF normalized into SVG + Y-flipped while archiving raw DXF), `.png`, or `.jpg` plans; extract native pixel dimensions (`cadWidthPx × cadHeightPx`) and convert floor geometry into Helmert-projected 3D collision polygons (`Extract 3D Walls`).
- **2-Point Helmert Georeferencing**: Full affine pixel-to-world (`pxToWorld` / `worldToPx`) projection applied consistently across the 2D interactive canvas, Three.js 3D floor slabs & CAD textures, and Android dynamic 2D canvas bounds.
- **N-Vertex Collision Walls & Nav Graph Authoring**: Draw arbitrary N-vertex (`>= 3`) wall polygons, edit buffer/strict-avoidance flags, configure node types (`corridor`, `room`, `stairs`, `elevator`, `entrance`) with `connectorGroup` IDs, and link/edit/delete intra-floor and cross-floor edges (`walkway`, `stairs`, `elevator`, directional/bidirectional) with cross-floor badges in 2D and vertical shafts in 3D.
- **QR Fiducial & Wi-Fi BSSID Anchors**: Place QR or Wi-Fi AP anchors directly on the CAD canvas or manage full BSSID MAC & Tx power records inline from Map Studio and the Anchors & Wi-Fi registry.
- **ARCore 3D Indoor Walkthrough & Offline Multi-Floor Navigation**: World-locked ARCore 3D (`com.google.ar:core` + OpenGL ES 2.0) maps IPS coordinates onto detected horizontal floor planes (`IpsArCoordMapper`), renders extruded 3D collision walls with depth occlusion, animated 3D floor corridor ribbons/chevrons, and rotating 3D destination/anchor beacons while scanning QR fiducials directly from `frame.acquireCameraImage()`, with graceful fallback to CameraX 2D overlay on non-ARCore devices.
- **2D Map Mode with `GMAPS_API_KEY` Notice**: Renders Google Maps indoor/building basemap beneath the Helmert-projected CAD floor vector overlay when configured, and displays a clear in-app notice banner if `GMAPS_API_KEY` is not yet set while keeping local CAD vector navigation fully functional.
- **Runtime Backend Base URL Settings & Strict Verification**: Configure or switch the Go backend Base URL at runtime from the **Settings** screen (accessible both before login and after login). Enforces strict syntax/host safety checks, blocks hidden cross-host redirects, and verifies live responses from both `/api/v1/health` (`service == "inertia-ips-go"`, `status == "ok"`) and `/api/v1/auth/bootstrap-status` (`requiresBootstrap` boolean) before saving to `EncryptedSharedPreferences`.

---

## Project Structure

```text
.
├── backend-go/                               # Pure Golang API & 500 ms WebSocket server
│   ├── cmd/server/main.go                    # Entry point, env loader, DB migration & Chi router
│   ├── migrations/0001_initial.sql           # Relational schema (inertia_* spatial & auth tables)
│   ├── drizzle/schema.ts                     # TypeScript schema reference aligned with Go SQL
│   └── internal/
│       ├── auth/auth.go                      # HS256 JWT signing/validation, bcrypt, refresh rotation
│       ├── cad/
│       │   ├── parser.go                     # SVG/DXF/PNG/JPG dimension decoder, DXF->SVG & wall extractor
│       │   └── parser_test.go                # Unit tests for CAD normalization, Helmert & wall extraction
│       ├── db/
│       │   ├── sqlite.go                     # Dual DB_DIALECT (sqlite / postgres), Rebind (? -> $N) & seed
│       │   ├── cad_seed.go                   # Seeded vector CAD floor SVGs & initial assets
│       │   └── store_test.go                 # Store & SQL rebind unit tests
│       ├── handlers/
│       │   ├── handlers.go                   # Building/Floor/CAD/Wall/Graph/Anchor/Bundle/Fleet handlers
│       │   └── handlers_test.go              # Helmert, CAD validation, CRUD & auth bootstrap unit tests
│       ├── middleware/enterprise.go          # RequestID, JSON audit telemetry, security headers, rate limit
│       ├── models/models.go                  # Domain models, telemetry payloads & diagnostics structs
│       ├── storage/rustfs.go                 # AWS SigV4 S3 uploader/downloader for RustFS + local mirror
│       └── ws/hub.go                         # 500 ms Gorilla WebSocket hub with origin allowlist
├── web-control-plane/                        # React 19 + Fluent UI 2 Spatial Control Plane
│   └── src/
│       ├── api/client.ts                     # Typed REST client with automatic JWT refresh
│       ├── components/
│       │   ├── NavRail.tsx                   # Fluent 2 icon-only Mica rail & CubeMultiple fleet nav
│       │   ├── FloorMapCanvas.tsx            # Google Maps + dynamic Helmert CAD SVG + vector/graph editor
│       │   ├── Floor3DExtruder.tsx           # Three.js multi-floor CAD slab texture, wall & shaft extruder
│       │   ├── AuthGateModal.tsx             # Sign-in & user registration dialog (in-memory JWT)
│       │   └── SystemStatusModal.tsx         # Live DB, RustFS S3, Google Maps & latency diagnostics
│       ├── pages/
│       │   ├── MapStudioPage.tsx             # Building/Floor CRUD, CAD upload/extract, Helmert, Graph & 3D
│       │   ├── LiveFleetPage.tsx             # Real-time 500 ms fleet positions & IMU/RSSI inspector
│       │   ├── AnchorsWifiPage.tsx           # QR fiducial & 802.11 Wi-Fi BSSID CRUD & search registry
│       │   └── BundleExportPage.tsx          # Signed building_bundle.json compilation & RustFS snapshots
│       ├── theme/fluentPurpleTheme.ts        # Microsoft Fluent 2 purple ramp & Mica/Acrylic surfaces
│       ├── types/ips.ts                      # Shared TypeScript domain contracts
│       └── utils/helmert.ts                  # Shared 2D/3D Helmert projection & floor bounds math
├── .github/workflows/
│   └── android-ci.yml                        # GitHub Actions CI/CD: unit tests, signed Debug/Release APK & AAB
├── mobile-android/                           # Native Kotlin + Jetpack Compose Android client
│   ├── gradle.properties                     # GMAPS_API_KEY, IPS_BACKEND_URL & SDK build flags
│   ├── gradle/wrapper/gradle-wrapper.properties
│   └── app/src/
│       ├── main/java/com/inertia/ips/
│       │   ├── MainActivity.kt               # Auth gate, Settings route, SQLite bundle sync & 500 ms uplink
│       │   ├── ar/
│       │   │   ├── ArCoreWalkthroughRenderer.kt  # OpenGL ES 2.0 3D walls, path chevrons, beacons & AR QR scan
│       │   │   ├── ArCoreWalkthroughView.kt      # ARCore session lifecycle, floor lock HUD & CameraX fallback
│       │   │   └── IpsArCoordMapper.kt           # Rigid 2D IPS <-> 3D ARCore world-space calibration
│       │   ├── data/                         # BundleDatabase.kt (offline SQLite) & SpatialModels.kt
│       │   ├── engine/                       # SensorFusionEngine.kt, ParticleFilter.kt, AStarRouter.kt
│       │   ├── network/
│       │   │   ├── ApiClient.kt              # OkHttp REST/WS + runtime Base URL + AES-256 EncryptedPrefs JWT
│       │   │   └── BackendUrlValidator.kt    # Strict syntax, anti-redirect & Inertia Go contract validator
│       │   └── ui/
│       │       ├── screens/                  # LoginScreen, SettingsScreen, NavigationScreen, Anchors, Calibration
│       │       └── theme/FluentTheme.kt      # Fluent 2 color & elevation tokens for Compose
│       └── test/java/com/inertia/ips/network/
│           └── BackendUrlValidatorTest.kt    # JVM unit tests for strict URL & health/auth contract checks
├── docs/                                     # Documentation & real application screenshots
├── src/                                      # Root Vite mount bridging web-control-plane
├── Inertia_Colab_Runtime.ipynb               # One-click Google Colab full-stack + Ngrok runtime
├── .env.example                              # Environment configuration template
├── .gitignore                                # Excludes local DB/storage, builds & aistudio assets
├── package.json                              # Frontend scripts & Golang dev launcher
└── vite.config.ts                            # Vite dev server proxying /api & /ws to Golang :18080
```

---

## Apps System Architecture

```text
+-----------------------------------------------------------------------------------+
|                        CLIENT TIERS (Zero Direct DB Access)                       |
|                                                                                   |
|  +-----------------------------------+     +-----------------------------------+  |
|  | Web Control Plane (React 19)      |     | Native Android App (Kotlin)       |  |
|  | - Fluent UI 2 (Mica / Acrylic)    |     | - Jetpack Compose + Fluent Tokens |  |
|  | - Google Maps JS (@vis.gl)        |     | - ARCore 3D + OpenGL ES (+CamX)   |  |
|  | - Three.js 3D Multi-Floor Extrude |     | - 50 Hz IMU + Weinberg PDR + PF   |  |
|  | - Shared Helmert Projection       |     | - Multi-Floor A* & Baro Connector |  |
|  | - In-Memory JWT (Zero Storage)    |     | - Settings Strict URL + EncPrefs  |  |
|  +-----------------+-----------------+     +-----------------+-----------------+  |
|                    | HTTPS REST + WSS (500ms)                | HTTPS REST + WSS   |
+--------------------+-----------------------------------------+--------------------+
                     |                                         |
                     v                                         v
+-----------------------------------------------------------------------------------+
|                      GOLANG API & REAL-TIME WEBSOCKET ENGINE                      |
|                            (backend-go / IPS_PORT=18080)                          |
|                                                                                   |
|  [AuthRateLimiter] -> [StructuredTelemetryMiddleware] -> [JWT + RBAC Middleware]  |
|                                                                                   |
|  - /api/v1/auth/*                                  (bcrypt, HS256 JWT, rotation)  |
|  - /api/v1/buildings & /buildings/:id/floors/*     (Multi-building & floor CRUD)  |
|  - /buildings/:id/floors/:fid/cad & extract-walls  (CAD parser + 3D wall extract) |
|  - /walls/*, /nodes/*, /edges/*, /anchors/*        (Spatial graph & anchor CRUD) |
|  - /api/v1/buildings/:id/bundle                    (Signed JSON -> RustFS S3)     |
|  - /api/v1/fleet/telemetry & /ws/telemetry         (Live telemetry + 500ms WS)    |
|  - /api/v1/system/status & /api/v1/health          (DB Dialect, RustFS & metrics) |
+--------------------+-----------------------------------------+--------------------+
                     |                                         |
         +-----------+-----------+                 +-----------+-----------+
         | DB_DIALECT Abstraction|                 | AWS SigV4 S3 Client   |
         | (Auto ? -> $N Rebind) |                 +-----------+-----------+
         v                                                     v
+-----------------------------------+           +-----------------------------------+
| SQLite (default) | PostgreSQL     |           | RustFS S3 Object Storage          |
| modernc.org/sqlite | pgx/v5 stdlib|           | (Building Bundles + CAD Assets)   |
+-----------------------------------+           +-----------------------------------+
```

### Key Architectural Guarantees

1. **Single Authoritative Golang Server (`backend-go`)**: No Node.js/Express application backend—Vite purely serves/proxies the React SPA during local development, while every REST endpoint, CAD parser, WebSocket frame, RBAC check, and S3 upload runs inside Go.
2. **Dual Database Dialect (`sqlite` & `postgres`)**: Runs zero-dependency SQLite locally by default (`DB_DIALECT=sqlite`) and switches seamlessly to PostgreSQL (`DB_DIALECT=postgres`) with automatic `? -> $N` SQL placeholder rebinding.
3. **Real RustFS S3 Integration**: Uploaded CAD drawings (`SVG`/`DXF`/`PNG`/`JPEG`) and versioned `building_bundle.json` snapshots upload directly to RustFS via AWS SigV4 (`RUSTFS_HOST`, `RUSTFS_BUCKET`, `RUSTFS_ACCESS_KEY`, `RUSTFS_SECRET_KEY`).
4. **Offline-First Mobile Sensor Fusion & ARCore 3D**: Android caches the compiled `building_bundle.json` inside local SQLite (`BundleDatabase.kt`), executing 50 Hz IMU Weinberg step detection, 250-particle filtering with strict wall-polygon collision culling, barometric floor changes aligned to vertical connectors, multi-floor A* pathfinding, ARCore 3D OpenGL corridor/wall/beacon projection (`CameraX` fallback), and runtime-verified backend endpoint switching.
5. **Enterprise Security & Audit Middleware**: Enforces `bcrypt` password hashing, short-lived HS256 JWTs with refresh-token rotation, role-based access (`admin`, `operator`, `field_user`), per-IP auth rate limiting, strict WebSocket `Origin` checks, `X-Request-ID` tracing, SVG CSP sandbox headers, and structured JSON telemetry logs.

---

## Tech Stack

| Layer | Technology | Purpose |
| :--- | :--- | :--- |
| **Backend API & WS** | Go 1.23+, `go-chi/chi/v5`, `gorilla/websocket`, `golang-jwt/jwt/v5` | REST API, CAD parser & wall extraction, RBAC auth, 500 ms fleet telemetry hub |
| **Database** | SQLite (`modernc.org/sqlite`) or PostgreSQL (`jackc/pgx/v5`) | Relational persistence (`inertia_*` schema) via `DB_DIALECT` |
| **Object Storage** | RustFS (`aws-sdk-go-v2/service/s3` SigV4) | CAD floor plan assets & immutable spatial bundle snapshots |
| **Web Control Plane** | React 19, TypeScript, Fluent UI React v9 (`@fluentui/react-components`), Tailwind CSS v4 | Fluent 2 Mica/Acrylic UI, multi-floor CAD Map Studio, fleet monitor, anchor registry |
| **3D & Mapping** | Three.js, `@vis.gl/react-google-maps` | Multi-floor 3D extrusion with projected CAD textures & georeferenced 2D overlay |
| **Mobile App** | Kotlin, Jetpack Compose, ARCore (`com.google.ar:core`), OpenGL ES 2.0, CameraX, ML Kit, Google Maps Compose, OkHttp, `EncryptedSharedPreferences` | ARCore 3D walkthrough, offline multi-floor A* & 250-PF, runtime Settings URL verification |
| **Mobile CI/CD** | GitHub Actions (`.github/workflows/android-ci.yml`), JDK 21, Gradle 8.9 | Automated unit testing, Debug/Release APK & AAB builds, v1/v2/v3 signing & tag releases |

---

## How to Build

### 1. Prerequisites

- **Go** `1.23+`
- **Node.js** `20+` & **npm**
- **Android Studio / JDK 17+** (for `mobile-android`)

### 2. Build Golang Backend (`backend-go`)

```bash
cd backend-go
go test ./...
CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o bin/ips-server ./cmd/server
```

### 3. Build Web Control Plane (`web-control-plane` & Vite Bundle)

```bash
npm install
npm run lint
npm run build
# Static production bundle emitted to ./dist
```

### 4. Build Native Android Field App (`mobile-android`)

Set `GMAPS_API_KEY` and `IPS_BACKEND_URL` in `mobile-android/local.properties`, `.env`, or via environment variables, then compile:

```bash
cd mobile-android
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
# APK output: app/build/outputs/apk/debug/app-debug.apk
```

> **Tip (Un-deployed Backend):** Even if you build the APK with default `http://10.0.2.2:18080`, you can configure and verify your live Go backend URL directly inside the Android app via the **Settings** screen (available on the Login screen and Calibration header) without rebuilding the APK.

### 5. Automated Android CI/CD (GitHub Actions)

`.github/workflows/android-ci.yml` automatically runs on `push` (`main`, `master`, `v*`), `pull_request`, and `workflow_dispatch`:

1. **`build-debug`**: Sets up JDK 21 + Gradle 8.9, accepts Android SDK licenses, runs `:app:testDebugUnitTest`, builds & signs `app-debug.apk` (v1/v2/v3 + `zipalign`), and uploads `inertia-ips-mobile-debug-apk`.
2. **`build-release`**: Runs on non-PR builds (and optionally publishes a GitHub Release on `v*` tags), builds and signs `app-release.apk` and `app-release.aab` using GitHub Secrets (or a temporary CI upload keystore if secrets are not yet configured).

Optional GitHub Repository **Secrets / Variables**:

| Name | Type | Description |
| :--- | :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | Secret | Base64-encoded `.jks` upload keystore for Play Store / signed APK |
| `STORE_PASSWORD` / `KEY_PASSWORD` / `KEY_ALIAS` | Secret | Keystore credentials (`KEY_ALIAS` defaults to `upload`) |
| `GMAPS_API_KEY` | Secret | Android Google Maps SDK key (if omitted, app shows missing-key notice + CAD vector map) |
| `IPS_BACKEND_URL` / `IPS_WS_URL` | Variable | Default compile-time backend URL (overridable anytime in app Settings) |

---

## How to Deploy

### 1. Configure Environment Variables

Copy `.env.example` to `.env` (or inject via your container orchestrator / Secret Manager):

| Variable | Default | Description |
| :--- | :--- | :--- |
| `IPS_PORT` | `18080` | Listen port for the Golang HTTP & WebSocket server |
| `JWT_SECRET` | *(ephemeral in dev)* | **Required in production.** 32+ byte high-entropy HS256 signing secret |
| `INITIAL_ADMIN_EMAIL` / `INITIAL_ADMIN_PASSWORD` | *(optional bootstrap)* | Optional first-boot admin credentials (if unset, first registered user becomes `admin`) |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000,http://127.0.0.1:3000` | Comma-separated allowed browser and WebSocket `Origin` values |
| `GMAPS_API_KEY` | *(optional — metric CAD fallback)* | Google Maps API key shared with Web Control Plane & Android SDK |
| `DB_DIALECT` | `sqlite` | Relational driver selector: `sqlite` or `postgres` |
| `DB_PATH` | `./backend-go/data/inertia_ips.db` | SQLite database file path when `DB_DIALECT=sqlite` |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `127.0.0.1` / `5432` / `inertia_ips` | PostgreSQL host, port & database name (`DB_DIALECT=postgres`) |
| `DB_USER` / `DB_PASSWORD` / `DB_SSLMODE` | `postgres` / *(empty)* / `disable` | PostgreSQL credentials & TLS mode (`require` recommended in prod) |
| `RUSTFS_HOST` / `RUSTFS_PORT` / `RUSTFS_USE_SSL` | `127.0.0.1` / `9000` / `false` | RustFS S3-compatible endpoint settings |
| `RUSTFS_REGION` / `RUSTFS_BUCKET` | `us-east-1` / `ips-spatial-assets` | S3 signing region and target bucket name |
| `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY` | *(optional local mirror)* | RustFS S3 access credentials |

### 2. Production Stack Rollout (PostgreSQL + RustFS + Go Binary + Reverse Proxy)

1. **Provision PostgreSQL & RustFS**: Create the target database (schema auto-migrates via `migrations/0001_initial.sql`) and your RustFS bucket (e.g., `inertia`).
2. **Export Production Environment**:
   ```bash
   export IPS_PORT="18080"
   export JWT_SECRET="$(openssl rand -base64 48)"
   export CORS_ALLOWED_ORIGINS="https://ips.example.com"

   export DB_DIALECT="postgres"
   export DB_HOST="pg.internal"
   export DB_PORT="5432"
   export DB_NAME="inertia_ips"
   export DB_USER="inertia_svc"
   export DB_PASSWORD="<strong-db-password>"
   export DB_SSLMODE="require"

   export RUSTFS_HOST="rustfs.internal"
   export RUSTFS_PORT="9000"
   export RUSTFS_USE_SSL="true"
   export RUSTFS_REGION="us-east-1"
   export RUSTFS_BUCKET="inertia"
   export RUSTFS_ACCESS_KEY="<rustfs-access-key>"
   export RUSTFS_SECRET_KEY="<rustfs-secret-key>"
   export GMAPS_API_KEY="<google-maps-api-key>"
   ```
3. **Start the Golang Service**:
   ```bash
   ./backend-go/bin/ips-server
   ```
4. **Serve Static Frontend & Proxy API/WebSockets Behind TLS (Nginx / Caddy / Cloud Run)**:
   - Serve `./dist` as static SPA files with fallback to `/index.html`.
   - Proxy `/api/*` and `/ws/*` (forwarding `Upgrade` and `Connection: upgrade` headers) to `http://127.0.0.1:18080`.
5. **Build & Distribute Android Production Release**:
   ```bash
   cd mobile-android
   IPS_BACKEND_URL="https://ips.example.com" \
   IPS_WS_URL="wss://ips.example.com/ws/telemetry" \
   GMAPS_API_KEY="<google-maps-android-key>" \
   ./gradlew bundleRelease
   ```
