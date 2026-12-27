# Kuda

A self-hosted personal location history server, interactive web timeline, and battery-efficient Android companion app modeled after **Google Maps Timeline**.

Kuda takes its name from the Russian adverb *куда*, meaning “where to?”

## Features

- **Single-container self-hosted server (`docker-compose.yml`)**: Go 1.24 + pure-Go SQLite (WAL mode) + embedded MapLibre GL JS web app. Zero external database services.
- **Google Maps Timeline UX** (web & Android):
  - Vector map with light/dark styles via OpenFreeMap (zero API key required).
  - Mode-colored traced routes (Driving, Walking, Cycling, Transit, Flying) with optional OSRM road-snapping.
  - Visit cards with business names, street addresses, dwell duration, category icons, and one-tap confirmation / candidate picking / Home & Work custom places.
  - Expandable calendar picker showing active days and daily summary stats.
- **Heatmap & Fog of War**:
  - Zoom-adaptive density heatmap across any date range.
  - Fog-of-War exploration veil that clears out everywhere you have traveled with explored-area readout.
- **Zero-Key Business Resolution**:
  - Checks user custom places (Home/Work/Named) and permanent local cache first.
  - Uses **OpenStreetMap Overpass API** + **Nominatim** with polite rate limiting (1 req/sec) and permanent caching.
  - Optional **Google Places API (New)** key and **OSRM** road-snapping URL configurable in `.env` or Settings.
- **Google Timeline Import & Exports**:
  - Auto-detects Android on-device `Timeline.json` (`semanticSegments`), legacy Takeout `Records.json` (`locations`), and legacy Takeout `Semantic Location History` (`timelineObjects`).
  - Exports date ranges as **GPX** or **GeoJSON**.
- **Battery-Healthy Android Tracking**:
  - Zero persistent foreground service — uses `PendingIntent` receivers with Play Services **Fused Location Provider**, **Activity Recognition**, and **Geofencing** (with automatic AOSP `LocationManager.FUSED_PROVIDER` + `Sensor.TYPE_SIGNIFICANT_MOTION` fallback).
  - 3-state adaptive machine (`STATIONARY_SLEEP` → `MOVING_BALANCED` → `MOVING_VEHICLE`) with hardware batching (`maxUpdateDelayMillis`), 120m exit geofences while stationary, and a 2-minute red-light guard.
  - Gzip-batched `WorkManager` uploads every 30 minutes, on visit arrival, or when 200+ points queue.
  - Designed in the Material 3 Expressive visual language of **Sustenance** and **Kestrel** (Google Sans Flex Chunky, Vivid Monet dynamic color, Kestrel floating frosted-glass pill nav, predictive-back card transitions).

## Quickstart (Server)

Add `kuda` under `services:` in your existing `docker-compose.yml` and `kuda_data` under the top-level `volumes:` key. If those sections already exist, copy only the entries beneath them.

```yaml
services:
  kuda:
    build:
      context: https://github.com/draumaz/kuda.git#main
      dockerfile: server/Dockerfile
    restart: unless-stopped
    ports:
      - "${KUDA_PORT:-8089}:8080"
    environment:
      KUDA_AUTH_TOKEN: "${KUDA_AUTH_TOKEN:?Set KUDA_AUTH_TOKEN in .env before starting}"
      KUDA_PORT: "8080"
      KUDA_DB_PATH: "/data/kuda.db"
      KUDA_GOOGLE_PLACES_KEY: "${KUDA_GOOGLE_PLACES_KEY:-}"
      KUDA_OSRM_URL: "${KUDA_OSRM_URL:-}"
    volumes:
      - kuda_data:/data

volumes:
  kuda_data:
```

Generate a token with `openssl rand -hex 32` and add `KUDA_AUTH_TOKEN=<generated-token>` to your Compose project's `.env` file. If port `8089` is taken, set `KUDA_PORT` in the same file to a free host port. See [`.env.example`](.env.example) for optional place lookup and road-snapping settings.

Run `docker compose up -d --build kuda` from your Compose directory to start just Kuda. Open `http://<host>:8089` (or your chosen port) and sign in with the token. Use the same URL and token in the Android app.

## Android App

```bash
cd android
# Ensure local.properties points to your Android SDK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

In the app onboarding (or Settings), enter your server URL (e.g. `http://192.168.1.10:8089`) and `KUDA_AUTH_TOKEN`, then grant foreground location, background location ("Allow all the time"), and physical activity permissions.

## License

GPL-3.0-or-later
