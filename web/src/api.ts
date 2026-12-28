export interface PlaceCandidate {
  id?: number;
  place_id?: number;
  name: string;
  category: string;
  address?: string;
  city?: string;
  country?: string;
  lat: number;
  lon: number;
  distance_m: number;
  score: number;
  provider: string;
}

export interface TimelineItem {
  visitParts?: TimelineItem[];
  id: number;
  kind: 'visit' | 'move';
  start_ms: number;
  end_ms: number;
  day_key: string;
  lat: number;
  lon: number;
  place_id?: number;
  place_name?: string;
  place_category?: string;
  place_address?: string;
  place_confidence?: number;
  user_confirmed: boolean;
  activity_mode?: string;
  distance_m: number;
  polyline?: [number, number][];
  snapped_polyline?: [number, number][];
  point_count: number;
  candidates?: PlaceCandidate[];
  retroactive_updated?: number;
}

export interface DaySummary {
  total_distance_m: number;
  moving_duration_ms: number;
  visit_count: number;
  distance_by_mode: Record<string, number>;
  duration_by_mode: Record<string, number>;
  point_count: number;
}

export interface DayTimelineResponse {
  starting_place?: {
    name?: string;
    address?: string;
    category?: string;
    lat: number;
    lon: number;
    previous_day?: boolean;
  };
  date: string;
  items: TimelineItem[];
  summary: DaySummary;
  raw_point_count: number;
}

export interface CalendarDayStat {
  point_count: number;
  visit_count: number;
  distance_m: number;
}

export interface CalendarResponse {
  month: string;
  days: Record<string, CalendarDayStat>;
}

export interface Place {
  id: number;
  provider: string;
  external_id?: string;
  name: string;
  category: string;
  address?: string;
  city?: string;
  country?: string;
  lat: number;
  lon: number;
  radius_m: number;
  is_custom: boolean;
  custom_label?: string;
  icon_hint?: string;
  updated_at_ms: number;
  visit_count?: number;
  total_dwell_ms?: number;
  last_visit_ms?: number;
}

export interface HeatmapCell {
  lat: number;
  lon: number;
  weight: number;
}

export interface BoundsBox {
  min_lat: number;
  min_lon: number;
  max_lat: number;
  max_lon: number;
  center_lat: number;
  center_lon: number;
}

export interface HeatmapResponse {
  cells: HeatmapCell[];
  total_points: number;
  explored_cells: number;
  cell_size_m: number;
  recent_bounds?: BoundsBox;
}

export interface SettingsPayload {
  google_places_api_key: string;
  google_places_key_set?: boolean;
  osrm_url: string;
  units: 'metric' | 'imperial';
  fog_radius_m: number;
  min_visit_minutes: number;
  auto_enrich_places: boolean;
}

export interface DeviceStat {
  device_id: string;
  name: string;
  last_seen_ms: number;
  last_battery_pct?: number;
  point_count: number;
}

export interface AdminOverview {
  server_version: string;
  uptime_seconds: number;
  db_path: string;
  db_size_bytes: number;
  total_points: number;
  total_visits: number;
  total_moves: number;
  total_places: number;
  custom_places: number;
  pending_places: number;
  oldest_point_ms: number;
  newest_point_ms: number;
  devices: DeviceStat[];
}

export interface ImportResponse {
  format: string;
  points_inserted: number;
  points_deduped: number;
  visits_seeded: number;
  places_seeded: number;
  days_recomputed: number;
}

export interface PingResponse {
  status: string;
  version: string;
  total_points: number;
  total_visits: number;
  total_places: number;
}

const TOKEN_KEY = 'kuda_auth_token';

export function getToken(): string {
  return localStorage.getItem(TOKEN_KEY) ?? '';
}

export function setToken(token: string): void {
  if (token.trim()) {
    localStorage.setItem(TOKEN_KEY, token.trim());
  } else {
    localStorage.removeItem(TOKEN_KEY);
  }
}

export function tzOffsetMinutes(): number {
  return -new Date().getTimezoneOffset();
}

async function apiFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = getToken();
  const headers = new Headers(init.headers);
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const res = await fetch(path, { ...init, headers });
  if (res.status === 401) {
    throw new Error('UNAUTHORIZED');
  }
  if (!res.ok) {
    let msg = `HTTP ${res.status}`;
    try {
      const data = await res.json();
      if (data?.error) msg = data.error;
    } catch {
      // ignore
    }
    throw new Error(msg);
  }
  return res.json() as Promise<T>;
}

export const api = {
  ping: () => apiFetch<PingResponse>('/v1/ping'),
  getDay: (date: string) =>
    apiFetch<DayTimelineResponse>(
      `/v1/timeline/day?date=${encodeURIComponent(date)}&tz_offset=${tzOffsetMinutes()}`,
    ),
  getCalendar: (month: string) =>
    apiFetch<CalendarResponse>(
      `/v1/timeline/calendar?month=${encodeURIComponent(month)}&tz_offset=${tzOffsetMinutes()}`,
    ),
  updateItem: (id: number, patch: Record<string, unknown>) =>
    apiFetch<TimelineItem>(`/v1/timeline/items/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  deleteItem: (id: number) =>
    apiFetch<{ status: string }>(`/v1/timeline/items/${id}`, { method: 'DELETE' }),
  refreshPlace: (id: number, name?: string) =>
    apiFetch<TimelineItem>(`/v1/timeline/items/${id}/refresh-place`, {
      method: 'POST',
      body: name ? JSON.stringify({ place_name: name }) : undefined,
    }),
  listPlaces: (q = '', custom = false) =>
    apiFetch<{ places: Place[] }>(
      `/v1/places?q=${encodeURIComponent(q)}&custom=${custom ? '1' : '0'}`,
    ),
  createPlace: (body: Partial<Place>) =>
    apiFetch<Place>('/v1/places', { method: 'POST', body: JSON.stringify(body) }),
  updatePlace: (id: number, body: Partial<Place>) =>
    apiFetch<Place>(`/v1/places/${id}`, { method: 'PATCH', body: JSON.stringify(body) }),
  deletePlace: (id: number) =>
    apiFetch<{ status: string }>(`/v1/places/${id}`, { method: 'DELETE' }),
  getHeatmap: (params: { from?: string; to?: string; zoom: number; bbox?: string }) => {
    const sp = new URLSearchParams({ zoom: params.zoom.toFixed(2) });
    if (params.from) sp.set('from', params.from);
    if (params.to) sp.set('to', params.to);
    if (params.bbox) sp.set('bbox', params.bbox);
    return apiFetch<HeatmapResponse>(`/v1/heatmap?${sp.toString()}`);
  },
  importGoogle: (file: File) => {
    const fd = new FormData();
    fd.append('file', file);
    return apiFetch<ImportResponse>('/v1/import/google', { method: 'POST', body: fd });
  },
  exportUrl: (format: 'gpx' | 'geojson', from?: string, to?: string) => {
    const sp = new URLSearchParams({ token: getToken() });
    if (from) sp.set('from', from);
    if (to) sp.set('to', to);
    return `/v1/export/${format}?${sp.toString()}`;
  },
  getSettings: () => apiFetch<SettingsPayload>('/v1/settings'),
  patchSettings: (patch: Record<string, unknown>) =>
    apiFetch<SettingsPayload>('/v1/settings', { method: 'PATCH', body: JSON.stringify(patch) }),
  getOverview: () => apiFetch<AdminOverview>('/v1/admin/overview'),
  vacuum: () => apiFetch<{ before_bytes: number; after_bytes: number }>('/v1/admin/vacuum', { method: 'POST' }),
  recompute: () => apiFetch<{ visits_queued: number }>('/v1/admin/recompute', { method: 'POST' }),
};
