import { dayFlight } from './dayFlight';
import maplibregl from 'maplibre-gl';
import type { BoundsBox, HeatmapCell, TimelineItem } from '../api';
import { escapeHtml, formatTime, modeMeta } from '../format';
import { MAP_STYLES } from './styles';

export type MapMode = 'timeline' | 'heatmap' | 'fog';

interface MapCallbacks {
  onSelectItem: (item: TimelineItem) => void;
  onViewportChange: (bounds: [number, number, number, number], zoom: number) => void;
}

export class MapController {
  private map: maplibregl.Map;
  private fogCanvas: HTMLCanvasElement;
  private fogCtx: CanvasRenderingContext2D;
  private markers: maplibregl.Marker[] = [];
  private items: TimelineItem[] = [];
  private heatmapCells: HeatmapCell[] = [];
  private mode: MapMode = 'timeline';
  private theme: 'light' | 'dark' = 'dark';
  private fogRadiusM = 120;
  private selectedId: number | null = null;
  private ready = false;
  private dayFrame: number | null = null;
  private moveTimer: number | null = null;
  private callbacks: MapCallbacks;

  constructor(container: HTMLElement, theme: 'light' | 'dark', callbacks: MapCallbacks) {
    this.theme = theme;
    this.callbacks = callbacks;

    this.map = new maplibregl.Map({
      container,
      style: MAP_STYLES[theme],
      center: [-122.4194, 37.7749],
      zoom: 12,
      attributionControl: { compact: true },
    });

    this.map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'bottom-right');

    this.fogCanvas = document.createElement('canvas');
    this.fogCanvas.className = 'fog-canvas';
    container.appendChild(this.fogCanvas);
    const ctx = this.fogCanvas.getContext('2d');
    if (!ctx) throw new Error('Could not initialize 2D fog canvas');
    this.fogCtx = ctx;

    this.map.on('movestart', e => {
      if (e.originalEvent) this.cancelDayFlight();
    });
    const interrupt = () => this.cancelDayFlight();
    container.addEventListener('pointerdown', interrupt, true);
    container.addEventListener('wheel', interrupt, { passive: true });
    this.map.on('remove', () => {
      interrupt();
      container.removeEventListener('pointerdown', interrupt, true);
      container.removeEventListener('wheel', interrupt);
    });

    this.map.on('load', () => {
      this.ready = true;
      this.ensureLayers();
      this.syncData();
      this.renderFog();
    });

    this.map.on('move', () => {
      if (this.mode === 'fog') {
        this.renderFog();
      }
    });

    this.map.on('moveend', () => {
      this.scheduleViewportCallback();
    });

    this.map.on('resize', () => {
      this.resizeFogCanvas();
      this.renderFog();
    });

    this.resizeFogCanvas();
  }

  private scheduleViewportCallback(): void {
    if (this.moveTimer !== null) {
      window.clearTimeout(this.moveTimer);
    }
    this.moveTimer = window.setTimeout(() => {
      const b = this.map.getBounds();
      this.callbacks.onViewportChange(
        [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()],
        this.map.getZoom(),
      );
    }, 220);
  }

  getBoundsAndZoom(): { bbox: string; zoom: number } {
    const b = this.map.getBounds();
    return {
      bbox: `${b.getWest().toFixed(5)},${b.getSouth().toFixed(5)},${b.getEast().toFixed(5)},${b.getNorth().toFixed(5)}`,
      zoom: this.map.getZoom(),
    };
  }

  setTheme(theme: 'light' | 'dark'): void {
    if (this.theme === theme) return;
    this.theme = theme;
    this.ready = false;
    this.map.setStyle(MAP_STYLES[theme]);
    this.map.once('style.load', () => {
      this.ready = true;
      this.ensureLayers();
      this.syncData();
      this.renderFog();
    });
  }

  setMode(mode: MapMode): void {
    this.cancelDayFlight();
    this.mode = mode;
    this.fogCanvas.style.display = mode === 'fog' ? 'block' : 'none';
    this.ensureLayers();
    this.syncVisibility();
    this.syncMarkers();
    if (mode === 'fog') {
      this.resizeFogCanvas();
      this.renderFog();
    }
    if (mode !== 'timeline') {
      this.scheduleViewportCallback();
    }
  }

  setFogRadius(radiusM: number): void {
    this.fogRadiusM = radiusM;
    if (this.mode === 'fog') this.renderFog();
  }

  setTimeline(items: TimelineItem[], fit = true, dayChanged = false): void {
    this.items = items;
    this.syncData();
    this.syncMarkers();
    if (fit && this.mode === 'timeline') {
      this.fitTimeline(dayChanged);
    }
  }

  setHeatmap(cells: HeatmapCell[]): void {
    this.heatmapCells = cells;
    if (this.ready) {
      const src = this.map.getSource('kuda-heatmap') as maplibregl.GeoJSONSource | undefined;
      if (src) {
        src.setData({
          type: 'FeatureCollection',
          features: cells.map((c) => ({
            type: 'Feature',
            geometry: { type: 'Point', coordinates: [c.lon, c.lat] },
            properties: { weight: c.weight },
          })),
        });
      }
    }
    if (this.mode === 'fog') {
      this.renderFog();
    }
  }

  highlightItem(id: number | null, fly = true): void {
    this.cancelDayFlight();
    this.selectedId = id;
    if (this.ready) {
      this.syncRouteData();
    }
    this.syncMarkers();
    if (!fly || id === null) return;
    const item = this.items.find((it) => it.id === id);
    if (!item) return;
    if (item.kind === 'visit') {
      this.map.flyTo({ center: [item.lon, item.lat], zoom: Math.max(this.map.getZoom(), 15.2), duration: 650 });
    } else {
      const pts = (item.snapped_polyline && item.snapped_polyline.length > 1)
        ? item.snapped_polyline
        : item.polyline;
      if (pts && pts.length >= 2) {
        const bounds = new maplibregl.LngLatBounds();
        for (const p of pts) bounds.extend(p);
        this.map.fitBounds(bounds, { padding: { top: 80, bottom: 80, left: 420, right: 80 }, duration: 650, maxZoom: 16 });
      }
    }
  }

  cancelDayFlight(): void {
    if (this.dayFrame !== null) cancelAnimationFrame(this.dayFrame);
    this.dayFrame = null;
  }

  private fitTimeline(dayChanged: boolean): void {
    this.cancelDayFlight();
    const bounds = new maplibregl.LngLatBounds();
    let hasAny = false;
    for (const it of this.items) {
      if (it.kind === 'visit') {
        bounds.extend([it.lon, it.lat]);
        hasAny = true;
      } else {
        const pts = (it.snapped_polyline && it.snapped_polyline.length > 1) ? it.snapped_polyline : it.polyline;
        if (pts) {
          for (const p of pts) {
            bounds.extend(p);
            hasAny = true;
          }
        }
      }
    }
    if (!hasAny) return;
    const isDesktop = window.innerWidth >= 820;
    const options = {
      padding: isDesktop
        ? { top: 90, bottom: 70, left: 440, right: 70 }
        : { top: 80, bottom: Math.min(340, window.innerHeight * 0.48), left: 40, right: 40 },
      maxZoom: 15.5,
    };
    if (!dayChanged) {
      this.map.fitBounds(bounds, { ...options, duration: 600 });
      return;
    }
    const target = this.map.cameraForBounds(bounds, options);
    if (!target?.center || target.zoom === undefined) return;
    this.map.stop();
    const origin = maplibregl.MercatorCoordinate.fromLngLat(this.map.getCenter());
    const dest = maplibregl.MercatorCoordinate.fromLngLat(target.center);
    const dx = dest.x - origin.x - Math.round(dest.x - origin.x);
    const dy = dest.y - origin.y;
    const canvas = this.map.getCanvas();
    const flight = dayFlight(Math.hypot(dx, dy), this.map.getZoom(), target.zoom,
      Math.max(canvas.clientWidth, canvas.clientHeight, 1));
    const bearing = this.map.getBearing();
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches ||
        (flight.negligible && Math.abs(bearing) < 0.01)) {
      this.map.jumpTo(target);
      return;
    }
    const start = performance.now();
    const tick = (now: number) => {
      const ms = now - start;
      if (ms >= 820) {
        this.dayFrame = null;
        this.map.jumpTo(target);
        return;
      }
      const { progress, zoom, p } = flight.sample(ms);
      const center = new maplibregl.MercatorCoordinate(origin.x + dx * progress, origin.y + dy * progress);
      this.map.jumpTo({ center: center.toLngLat(), zoom, bearing: bearing * (1 - p) });
      this.dayFrame = requestAnimationFrame(tick);
    };
    this.dayFrame = requestAnimationFrame(tick);
  }

  fitHeatmap(recentBounds?: BoundsBox): void {
    if (recentBounds) {
      if (
        recentBounds.max_lat - recentBounds.min_lat >= 0.004 ||
        recentBounds.max_lon - recentBounds.min_lon >= 0.004
      ) {
        this.map.fitBounds(
          [
            [recentBounds.min_lon, recentBounds.min_lat],
            [recentBounds.max_lon, recentBounds.max_lat],
          ],
          { padding: 80, maxZoom: 13.5, duration: 500 },
        );
      } else {
        this.map.flyTo({
          center: [recentBounds.center_lon, recentBounds.center_lat],
          zoom: 13.5,
          duration: 500,
        });
      }
      return;
    }
    if (this.heatmapCells.length === 0) return;
    const bounds = new maplibregl.LngLatBounds();
    for (const c of this.heatmapCells.slice(0, 5000)) {
      bounds.extend([c.lon, c.lat]);
    }
    this.map.fitBounds(bounds, { padding: 80, maxZoom: 13.5, duration: 500 });
  }

  private ensureLayers(): void {
    if (!this.ready) return;

    if (!this.map.getSource('kuda-routes')) {
      this.map.addSource('kuda-routes', {
        type: 'geojson',
        data: { type: 'FeatureCollection', features: [] },
      });
    }
    if (!this.map.getLayer('kuda-routes-casing')) {
      this.map.addLayer({
        id: 'kuda-routes-casing',
        type: 'line',
        source: 'kuda-routes',
        layout: { 'line-join': 'round', 'line-cap': 'round' },
        paint: {
          'line-color': this.theme === 'dark' ? '#091110' : '#ffffff',
          'line-width': ['case', ['get', 'selected'], 11, 7],
          'line-opacity': 0.72,
        },
      });
    }
    if (!this.map.getLayer('kuda-routes-solid')) {
      this.map.addLayer({
        id: 'kuda-routes-solid',
        type: 'line',
        source: 'kuda-routes',
        filter: ['!', ['get', 'dashed']],
        layout: { 'line-join': 'round', 'line-cap': 'round' },
        paint: {
          'line-color': ['get', 'color'],
          'line-width': ['case', ['get', 'selected'], 6.5, 4.5],
          'line-opacity': ['case', ['get', 'selected'], 1.0, 0.9],
        },
      });
    }
    if (!this.map.getLayer('kuda-routes-dashed')) {
      this.map.addLayer({
        id: 'kuda-routes-dashed',
        type: 'line',
        source: 'kuda-routes',
        filter: ['==', ['get', 'dashed'], true],
        layout: { 'line-join': 'round', 'line-cap': 'round' },
        paint: {
          'line-color': ['get', 'color'],
          'line-width': ['case', ['get', 'selected'], 5.5, 4],
          'line-dasharray': [1.2, 1.8],
          'line-opacity': 0.95,
        },
      });
    }

    if (!this.map.getSource('kuda-heatmap')) {
      this.map.addSource('kuda-heatmap', {
        type: 'geojson',
        data: { type: 'FeatureCollection', features: [] },
      });
    }
    if (!this.map.getLayer('kuda-heatmap-layer')) {
      this.map.addLayer({
        id: 'kuda-heatmap-layer',
        type: 'heatmap',
        source: 'kuda-heatmap',
        paint: {
          'heatmap-weight': ['interpolate', ['linear'], ['get', 'weight'], 1, 0.25, 25, 1.0],
          'heatmap-intensity': ['interpolate', ['linear'], ['zoom'], 4, 0.8, 15, 2.2],
          'heatmap-color': [
            'interpolate',
            ['linear'],
            ['heatmap-density'],
            0, 'rgba(0,0,0,0)',
            0.18, 'rgba(13, 148, 136, 0.5)',
            0.42, 'rgba(75, 232, 200, 0.78)',
            0.68, 'rgba(250, 204, 21, 0.9)',
            1, 'rgba(244, 63, 94, 0.95)',
          ],
          'heatmap-radius': ['interpolate', ['linear'], ['zoom'], 4, 8, 10, 18, 14, 28, 17, 36],
          'heatmap-opacity': 0.88,
        },
      });
    }

    this.syncVisibility();
  }

  private syncVisibility(): void {
    if (!this.ready) return;
    const showTimeline = this.mode === 'timeline' ? 'visible' : 'none';
    const showHeat = this.mode === 'heatmap' ? 'visible' : 'none';
    for (const id of ['kuda-routes-casing', 'kuda-routes-solid', 'kuda-routes-dashed']) {
      if (this.map.getLayer(id)) this.map.setLayoutProperty(id, 'visibility', showTimeline);
    }
    if (this.map.getLayer('kuda-heatmap-layer')) {
      this.map.setLayoutProperty('kuda-heatmap-layer', 'visibility', showHeat);
    }
  }

  private syncData(): void {
    if (!this.ready) return;
    this.syncRouteData();
    this.setHeatmap(this.heatmapCells);
  }

  private syncRouteData(): void {
    const src = this.map.getSource('kuda-routes') as maplibregl.GeoJSONSource | undefined;
    if (!src) return;
    const features = this.items
      .filter((it) => it.kind === 'move')
      .map((it) => {
        const coords = (it.snapped_polyline && it.snapped_polyline.length > 1)
          ? it.snapped_polyline
          : (it.polyline ?? []);
        if (coords.length < 2) return null;
        const meta = modeMeta(it.activity_mode);
        return {
          type: 'Feature' as const,
          geometry: { type: 'LineString' as const, coordinates: coords },
          properties: {
            id: it.id,
            color: meta.color,
            dashed: meta.dashed,
            selected: it.id === this.selectedId,
          },
        };
      })
      .filter((f): f is NonNullable<typeof f> => f !== null);
    src.setData({ type: 'FeatureCollection', features });
  }

  private syncMarkers(): void {
    for (const m of this.markers) m.remove();
    this.markers = [];
    if (this.mode !== 'timeline') return;

    let idx = 0;
    for (const it of this.items) {
      if (it.kind !== 'visit') continue;
      idx++;
      const el = document.createElement('button');
      el.type = 'button';
      const isSelected = it.id === this.selectedId;
      el.className = `visit-pin${isSelected ? ' selected' : ''}${it.user_confirmed ? ' confirmed' : ''}`;
      el.textContent = String(idx);
      const title = it.place_name || 'Unknown Place';
      el.title = `${title} (${formatTime(it.start_ms)} – ${formatTime(it.end_ms)})`;
      el.setAttribute('aria-label', title);

      const popup = new maplibregl.Popup({ offset: 18, closeButton: false, className: 'kuda-popup' }).setHTML(
        `<strong>${escapeHtml(title)}</strong><div class="popup-time">${escapeHtml(formatTime(it.start_ms))} – ${escapeHtml(formatTime(it.end_ms))}</div>`,
      );
      el.addEventListener('mouseenter', () => popup.setLngLat([it.lon, it.lat]).addTo(this.map));
      el.addEventListener('mouseleave', () => popup.remove());
      el.addEventListener('click', (e) => {
        e.stopPropagation();
        this.cancelDayFlight();
        this.callbacks.onSelectItem(it);
      });

      const marker = new maplibregl.Marker({ element: el, anchor: 'center' })
        .setLngLat([it.lon, it.lat])
        .addTo(this.map);
      this.markers.push(marker);
    }
  }

  private resizeFogCanvas(): void {
    const parent = this.fogCanvas.parentElement;
    if (!parent) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = parent.clientWidth;
    const h = parent.clientHeight;
    this.fogCanvas.width = Math.max(1, Math.floor(w * dpr));
    this.fogCanvas.height = Math.max(1, Math.floor(h * dpr));
    this.fogCanvas.style.width = `${w}px`;
    this.fogCanvas.style.height = `${h}px`;
    this.fogCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
  }

  private renderFog(): void {
    if (this.mode !== 'fog') return;
    const w = this.fogCanvas.clientWidth;
    const h = this.fogCanvas.clientHeight;
    const ctx = this.fogCtx;

    ctx.globalCompositeOperation = 'source-over';
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = this.theme === 'dark' ? 'rgba(6, 12, 11, 0.78)' : 'rgba(18, 28, 26, 0.62)';
    ctx.fillRect(0, 0, w, h);

    if (this.heatmapCells.length === 0) return;

    // Convert fog radius in meters to screen pixels at the current center latitude & zoom.
    const centerLat = this.map.getCenter().lat;
    const metersPerPx = (156543.03392 * Math.cos((centerLat * Math.PI) / 180)) / Math.pow(2, this.map.getZoom());
    const radiusPx = Math.max(10, Math.min(84, this.fogRadiusM / Math.max(0.1, metersPerPx)));

    ctx.globalCompositeOperation = 'destination-out';
    for (const c of this.heatmapCells) {
      const pt = this.map.project([c.lon, c.lat]);
      if (pt.x < -radiusPx || pt.y < -radiusPx || pt.x > w + radiusPx || pt.y > h + radiusPx) continue;
      const g = ctx.createRadialGradient(pt.x, pt.y, radiusPx * 0.25, pt.x, pt.y, radiusPx);
      g.addColorStop(0, 'rgba(0,0,0,1)');
      g.addColorStop(0.65, 'rgba(0,0,0,0.85)');
      g.addColorStop(1, 'rgba(0,0,0,0)');
      ctx.fillStyle = g;
      ctx.beginPath();
      ctx.arc(pt.x, pt.y, radiusPx, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.globalCompositeOperation = 'source-over';
  }
}
