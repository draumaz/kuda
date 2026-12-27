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

```bash
cp .env.example .env
# Edit .env and set KUDA_AUTH_TOKEN (e.g. `openssl rand -hex 32`)
docker compose up -d --build
```

Open `http://<host>:<KUDA_PORT>` in a browser and paste your `KUDA_AUTH_TOKEN`.

## Android App

```bash
cd android
# Ensure local.properties points to your Android SDK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

In the app onboarding (or Settings), enter your server URL (e.g. `http://192.168.1.10:8089`) and `KUDA_AUTH_TOKEN`, then grant foreground location, background location ("Allow all the time"), and physical activity permissions.

## License

GPL-3.0-or-later
