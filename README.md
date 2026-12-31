# ![Kuda — Self-hosted location history](docs/images/hero.webp)

Kuda is a self-hosted alternative to **Google Maps Timeline**. Record your trips with the Android app, explore your routes and visits on the web, or import your history from Google Takeout.

Kuda takes its name from the Russian adverb *куда*, meaning “where to?”

[Set up the server](#quickstart-server) · [Build the Android app](#android-app)

## Screenshots

Follow a day in Paris, confirm a nearby place, and explore a heatmap of frequent stops. These screenshots use fictional trips and visits.

<p align="center">
  <img src="docs/images/android-timeline.webp" width="32%" alt="Android timeline showing a bike ride from the Eiffel Tower and a walk to the Louvre">
  <img src="docs/images/android-visit.webp" width="32%" alt="Edit Visit sheet with nearby place suggestions around the Eiffel Tower">
  <img src="docs/images/android-heatmap.webp" width="32%" alt="Dark-mode heatmap of sample stops across Paris">
</p>

On the web, numbered stops link the day's itinerary to the map. Solid orange lines show cycling and dashed mint lines show walking.

![Web timeline with five stops along the Seine and a breakdown of travel times and distances](docs/images/web-timeline.webp)

<sub>Maps by [OpenFreeMap](https://openfreemap.org/) and [OpenMapTiles](https://openmaptiles.org/). Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).</sub>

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
  - New points schedule a batched upload after two minutes. Confirmed arrivals and queues of 200+ points request an immediate upload. A 15-minute periodic sync provides a fallback. Android background limits and network availability can delay uploads.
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

For smaller downloads and release signing, see [Android release packaging](docs/android-releases.md).

During setup or in Settings, enter your server URL (e.g. `http://192.168.1.10:8089`) and `KUDA_AUTH_TOKEN`. To record trips, grant precise location, background location ("Allow all the time"), and physical activity permissions.

To view and edit your timeline on a tablet without recording its location, turn off **Background Tracking** during setup or choose **Settings → Tracking Efficiency → Off**. This applies only to that device. No location or activity permissions are needed.

## License

GPL-3.0-or-later
