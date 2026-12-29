import { collapseVisits } from './collapseVisits';
import { api, getToken, setToken, type CalendarResponse, type DayTimelineResponse } from './api';
import { openStartingPlaceModal, openImportModal, openPlacesModal, openSettingsModal } from './components/Modals';
import { renderPlaceEditor } from './components/PlaceEditor';
import {
  addDays,
  categoryIcon,
  escapeHtml,
  formatDateHeading,
  formatDistance,
  formatDuration,
  formatTime,
  modeMeta,
  todayIso,
} from './format';
import { MapController, type MapMode } from './map/MapController';
import './styles.css';

interface AppState {
  theme: 'light' | 'dark';
  units: 'metric' | 'imperial';
  fogRadiusM: number;
  mode: MapMode;
  selectedDate: string;
  day: DayTimelineResponse | null;
  calendarOpen: boolean;
  calendarMonth: string;
  calendar: CalendarResponse | null;
  selectedItemId: number | null;
  exploreRange: 'all' | 'year' | 'month' | '7d';
  exploredCells: number;
  exploredPoints: number;
}

const appRoot = document.getElementById('app')!;

const state: AppState = {
  theme: (localStorage.getItem('kuda_theme') as 'light' | 'dark' | null) ??
    (window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'),
  units: 'imperial',
  fogRadiusM: 120,
  mode: 'timeline',
  selectedDate: todayIso(),
  day: null,
  calendarOpen: false,
  calendarMonth: todayIso().slice(0, 7),
  calendar: null,
  selectedItemId: null,
  exploreRange: 'all',
  exploredCells: 0,
  exploredPoints: 0,
};

document.documentElement.dataset.theme = state.theme;

let mapCtrl: MapController | null = null;
let sidebarEl: HTMLElement | null = null;
let exploreBarEl: HTMLElement | null = null;
let modalRoot: HTMLElement | null = null;

function clearModals(): void {
  if (modalRoot) modalRoot.innerHTML = '';
}

function renderAuthScreen(errorMsg = ''): void {
  appRoot.innerHTML = `
    <div class="auth-screen">
      <form class="auth-card" data-form>
        <div class="brand">
          <span class="brand-dot"></span>
          <h1>Kuda</h1>
        </div>
        <p class="muted">Enter your self-hosted server bearer token (<code>KUDA_AUTH_TOKEN</code>) to view your location timeline.</p>
        <label class="field">
          <span>Auth Token</span>
          <input type="password" data-token autocomplete="current-password" placeholder="Paste KUDA_AUTH_TOKEN" required />
        </label>
        ${errorMsg ? `<div class="auth-error">${escapeHtml(errorMsg)}</div>` : ''}
        <button class="pill-btn primary" type="submit"><span class="ms">login</span> Unlock Timeline</button>
      </form>
    </div>
  `;
  const form = appRoot.querySelector<HTMLFormElement>('[data-form]')!;
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const token = appRoot.querySelector<HTMLInputElement>('[data-token]')!.value.trim();
    if (!token) return;
    setToken(token);
    try {
      await api.ping();
      await bootMain();
    } catch {
      setToken('');
      renderAuthScreen('Invalid token or server unreachable.');
    }
  });
}

async function bootMain(): Promise<void> {
  try {
    const st = await api.getSettings();
    state.units = st.units;
    state.fogRadiusM = st.fog_radius_m;
  } catch (e) {
    if ((e as Error).message === 'UNAUTHORIZED') {
      renderAuthScreen('Session expired or token changed.');
      return;
    }
  }

  appRoot.innerHTML = `
    <div class="map-shell">
      <div class="map-container" id="map"></div>
      <nav class="top-nav" id="topNav"></nav>
      <aside class="timeline-sidebar" id="sidebar"></aside>
      <div class="explore-bar" id="exploreBar" style="display:none"></div>
      <div id="modalRoot"></div>
    </div>
  `;

  sidebarEl = document.getElementById('sidebar')!;
  exploreBarEl = document.getElementById('exploreBar')!;
  modalRoot = document.getElementById('modalRoot')!;

  mapCtrl = new MapController(document.getElementById('map')!, state.theme, {
    onSelectItem: (item) => {
      state.selectedItemId = item.id;
      renderSidebar();
      if (modalRoot) {
        clearModals();
        renderPlaceEditor(modalRoot, item, state.units, {
          onSaved: () => {
            clearModals();
            void loadDay(state.selectedDate, false);
          },
          onClose: clearModals,
        });
      }
    },
    onViewportChange: () => {
      if (state.mode !== 'timeline') {
        void loadHeatmap();
      }
    },
  });
  mapCtrl.setFogRadius(state.fogRadiusM);

  renderTopNav();
  renderExploreBar();
  await loadDay(state.selectedDate, true);
}

function renderTopNav(): void {
  const nav = document.getElementById('topNav');
  if (!nav) return;
  nav.innerHTML = `
    <button class="nav-pill ${state.mode === 'timeline' ? 'active' : ''}" data-mode="timeline">
      <span class="ms">timeline</span><span class="label">Timeline</span>
    </button>
    <button class="nav-pill ${state.mode === 'heatmap' ? 'active' : ''}" data-mode="heatmap">
      <span class="ms">local_fire_department</span><span class="label">Heatmap</span>
    </button>
    <button class="nav-pill ${state.mode === 'fog' ? 'active' : ''}" data-mode="fog">
      <span class="ms">explore</span><span class="label">Fog of War</span>
    </button>
    <span class="nav-sep"></span>
    <button class="nav-pill" data-open="places" title="Places">
      <span class="ms">place</span><span class="label">Places</span>
    </button>
    <button class="nav-pill" data-open="import" title="Import & Export">
      <span class="ms">upload</span><span class="label">Import</span>
    </button>
    <button class="nav-pill" data-open="settings" title="Settings">
      <span class="ms">settings</span>
    </button>
    <button class="nav-pill" data-theme-toggle title="Toggle light/dark">
      <span class="ms">${state.theme === 'dark' ? 'light_mode' : 'dark_mode'}</span>
    </button>
  `;

  nav.querySelectorAll<HTMLButtonElement>('[data-mode]').forEach((b) => {
    b.addEventListener('click', () => {
      const m = b.dataset.mode as MapMode;
      state.mode = m;
      renderTopNav();
      if (sidebarEl) sidebarEl.style.display = m === 'timeline' ? 'flex' : 'none';
      if (exploreBarEl) exploreBarEl.style.display = m === 'timeline' ? 'none' : 'flex';
      mapCtrl?.setMode(m);
      if (m !== 'timeline') {
        void loadHeatmap(true);
      }
    });
  });

  nav.querySelector('[data-open="places"]')?.addEventListener('click', () => {
    if (!modalRoot) return;
    clearModals();
    void openPlacesModal(modalRoot, clearModals, (lat, lon) => {
      state.mode = 'timeline';
      renderTopNav();
      if (sidebarEl) sidebarEl.style.display = 'flex';
      if (exploreBarEl) exploreBarEl.style.display = 'none';
      mapCtrl?.setMode('timeline');
      const fake = { id: -1, kind: 'visit' as const, lat, lon, start_ms: 0, end_ms: 0, day_key: '', user_confirmed: false, distance_m: 0, point_count: 0 };
      mapCtrl?.setTimeline([...(state.day?.items ?? []), fake], false);
      mapCtrl?.highlightItem(-1, true);
    });
  });

  nav.querySelector('[data-open="import"]')?.addEventListener('click', () => {
    if (!modalRoot) return;
    clearModals();
    openImportModal(
      modalRoot,
      () => {
        void loadDay(state.selectedDate, true);
        if (state.mode !== 'timeline') void loadHeatmap(true);
      },
      clearModals,
    );
  });

  nav.querySelector('[data-open="settings"]')?.addEventListener('click', () => {
    if (!modalRoot) return;
    clearModals();
    void openSettingsModal(
      modalRoot,
      async () => {
        const st = await api.getSettings();
        state.units = st.units;
        state.fogRadiusM = st.fog_radius_m;
        mapCtrl?.setFogRadius(state.fogRadiusM);
        await loadDay(state.selectedDate, false);
      },
      () => {
        clearModals();
        renderAuthScreen();
      },
      clearModals,
    );
  });

  nav.querySelector('[data-theme-toggle]')?.addEventListener('click', () => {
    state.theme = state.theme === 'dark' ? 'light' : 'dark';
    localStorage.setItem('kuda_theme', state.theme);
    document.documentElement.dataset.theme = state.theme;
    mapCtrl?.setTheme(state.theme);
    renderTopNav();
  });
}

function renderExploreBar(): void {
  if (!exploreBarEl) return;
  const ranges: { id: AppState['exploreRange']; label: string }[] = [
    { id: 'all', label: 'All Time' },
    { id: 'year', label: '1 Year' },
    { id: 'month', label: '30 Days' },
    { id: '7d', label: '7 Days' },
  ];
  const areaKm2 = (state.exploredCells * 0.012).toFixed(1);
  exploreBarEl.innerHTML = `
    ${ranges.map((r) => `
      <button class="range-chip ${state.exploreRange === r.id ? 'active' : ''}" data-range="${r.id}">${r.label}</button>
    `).join('')}
    <span class="explore-stat">${state.exploredCells.toLocaleString()} cells (~${areaKm2} km²) · ${state.exploredPoints.toLocaleString()} pts</span>
  `;
  exploreBarEl.querySelectorAll<HTMLButtonElement>('[data-range]').forEach((b) => {
    b.addEventListener('click', () => {
      state.exploreRange = b.dataset.range as AppState['exploreRange'];
      renderExploreBar();
      void loadHeatmap(false);
    });
  });
}

function exploreFromDate(): string | undefined {
  const now = new Date();
  if (state.exploreRange === '7d') return addDays(todayIso(), -7);
  if (state.exploreRange === 'month') return addDays(todayIso(), -30);
  if (state.exploreRange === 'year') {
    now.setFullYear(now.getFullYear() - 1);
    return now.toISOString().slice(0, 10);
  }
  return undefined;
}

async function loadHeatmap(fit = false): Promise<void> {
  if (!mapCtrl) return;
  const vp = mapCtrl.getBoundsAndZoom();
  const res = await api.getHeatmap({
    from: exploreFromDate(),
    zoom: fit ? 10 : vp.zoom,
    bbox: fit ? undefined : vp.bbox,
  });
  state.exploredCells = res.explored_cells;
  state.exploredPoints = res.total_points;
  mapCtrl.setHeatmap(res.cells);
  renderExploreBar();
  if (fit) mapCtrl.fitHeatmap(res.recent_bounds);
}

let dayRequest = 0;

async function loadDay(date: string, fit = true): Promise<void> {
  const request = ++dayRequest;
  const dayChanged = date !== state.selectedDate;
  if (dayChanged) mapCtrl?.cancelDayFlight();
  state.selectedDate = date;
  state.selectedItemId = null;
  try {
    const day = await api.getDay(date);
    if (request !== dayRequest) return;
    state.day = collapseVisits(day);
    renderSidebar();
    mapCtrl?.setTimeline(state.day.items, fit, dayChanged);
  } catch (e) {
    if (request !== dayRequest) return;
    if ((e as Error).message === 'UNAUTHORIZED') {
      renderAuthScreen('Session expired.');
    }
  }
}

async function loadCalendar(month: string): Promise<void> {
  state.calendarMonth = month;
  state.calendar = await api.getCalendar(month);
  renderSidebar();
}

function renderStartingPlace(day: DayTimelineResponse | null): string {
  const move = day?.items[0];
  if (!day || move?.kind !== 'move') return '';
  const place = move.place_name ? {
    name: move.place_name, address: move.place_address, category: move.place_category,
    previous_day: false,
  } : day.starting_place;
  const point = place && "lon" in place ? [place.lon, place.lat] : move.polyline?.[0] ?? move.snapped_polyline?.[0];
  const detail = place?.address || (point ? `${point[1].toFixed(4)}, ${point[0].toFixed(4)}` : 'Location unavailable');
  return `
    <button class="visit-card starting-place" aria-label="Edit starting place">
      <span class="badge-circle"><span class="ms">${categoryIcon(place?.category)}</span></span>
      <div class="visit-content">
        <div class="visit-title"><strong>${escapeHtml(place?.name || 'Starting point')}</strong></div>
        <div class="visit-addr">${escapeHtml(detail)}</div>
        <div class="visit-time">${place?.previous_day ? 'Last place from previous day' : 'Start of route'}</div>
      </div>
      <span class="ms">edit</span>
    </button>
  `;
}

function renderSidebar(): void {
  if (!sidebarEl) return;
  const day = state.day;
  const items = day?.items ?? [];
  const summary = day?.summary;

  sidebarEl.innerHTML = `
    <div class="brand-bar">
      <div class="brand">
        <span class="brand-dot"></span>
        <h1>Kuda</h1>
      </div>
      <button class="pill-btn subtle" data-today style="padding:5px 12px;font-size:12px">Today</button>
    </div>

    <div class="date-bar">
      <button class="icon-btn" data-prev aria-label="Previous day"><span class="ms">chevron_left</span></button>
      <div class="date-center">
        <button class="date-btn" data-toggle-cal>
          <span class="ms" style="font-size:17px">calendar_month</span>
          ${escapeHtml(formatDateHeading(state.selectedDate))}
        </button>
      </div>
      <button class="icon-btn" data-next aria-label="Next day"><span class="ms">chevron_right</span></button>
    </div>

    ${state.calendarOpen ? renderCalendarHtml() : ''}

    ${summary && (summary.visit_count > 0 || summary.total_distance_m > 0) ? `
      <div class="summary-strip">
        <span class="kpi-chip"><span class="ms">route</span>${escapeHtml(formatDistance(summary.total_distance_m, state.units))}</span>
        <span class="kpi-chip"><span class="ms">schedule</span>${escapeHtml(formatDuration(summary.moving_duration_ms))}</span>
        <span class="kpi-chip"><span class="ms">place</span>${summary.visit_count} ${summary.visit_count === 1 ? 'place' : 'places'}</span>
      </div>
    ` : ''}

    <div class="timeline-list">
      ${renderStartingPlace(day)}
      ${items.length === 0 ? `
        <div class="empty-state">
          <span class="ms large">location_off</span>
          <strong>No timeline entries for this day</strong>
          <small>${day?.raw_point_count ? `${day.raw_point_count} raw points recorded.` : 'Sync your Android phone or import Google Timeline JSON.'}</small>
        </div>
      ` : items.map((it) => {
        const timeSummary = escapeHtml(`${formatTime(it.start_ms)} – ${formatTime(it.end_ms)} · ${formatDuration(it.end_ms - it.start_ms)}`);
        if (it.kind === 'visit') {
          const title = it.place_name || 'Resolving place…';
          return `
            <div class="visit-card ${state.selectedItemId === it.id ? 'selected' : ''}" data-item="${it.id}">
              <span class="badge-circle ${it.user_confirmed ? 'custom' : ''}">
                <span class="ms">${categoryIcon(it.place_category)}</span>
              </span>
              <div class="visit-content">
                <div class="visit-title">
                  <strong>${escapeHtml(title)}</strong>
                  ${it.user_confirmed ? '<span class="ms" style="font-size:15px;color:var(--primary)" title="Confirmed">verified</span>' : ''}
                </div>
                <div class="visit-addr">${escapeHtml(it.place_address || `${it.lat.toFixed(4)}, ${it.lon.toFixed(4)}`)}</div>
                <div class="visit-time">${timeSummary}</div>
              </div>
            </div>
          `;
        }
        const meta = modeMeta(it.activity_mode);
        return `
          <div class="move-row" data-item="${it.id}" style="--mc:${meta.color}">
            <span class="move-bar"></span>
            <span class="ms">${meta.icon}</span>
            <span class="move-info">
              <strong>${meta.label}</strong> · ${escapeHtml(formatDistance(it.distance_m, state.units))}<br>
              ${timeSummary}
            </span>
          </div>
        `;
      }).join('')}
    </div>
  `;

  sidebarEl.querySelector('.starting-place')?.addEventListener('click', () => {
    if (!modalRoot || !day) return;
    clearModals();
    openStartingPlaceModal(modalRoot, items[0], day.starting_place?.name, clearModals, () => {
      clearModals();
      void loadDay(state.selectedDate, false);
    });
  });
  sidebarEl.querySelector('[data-today]')?.addEventListener('click', () => void loadDay(todayIso(), true));
  sidebarEl.querySelector('[data-prev]')?.addEventListener('click', () => void loadDay(addDays(state.selectedDate, -1), true));
  sidebarEl.querySelector('[data-next]')?.addEventListener('click', () => void loadDay(addDays(state.selectedDate, 1), true));
  sidebarEl.querySelector('[data-toggle-cal]')?.addEventListener('click', () => {
    state.calendarOpen = !state.calendarOpen;
    if (state.calendarOpen) {
      void loadCalendar(state.selectedDate.slice(0, 7));
    } else {
      renderSidebar();
    }
  });

  sidebarEl.querySelector('[data-cal-prev]')?.addEventListener('click', () => {
    const [y, m] = state.calendarMonth.split('-').map(Number);
    const prev = new Date(y, m - 2, 1);
    void loadCalendar(`${prev.getFullYear()}-${String(prev.getMonth() + 1).padStart(2, '0')}`);
  });
  sidebarEl.querySelector('[data-cal-next]')?.addEventListener('click', () => {
    const [y, m] = state.calendarMonth.split('-').map(Number);
    const next = new Date(y, m, 1);
    void loadCalendar(`${next.getFullYear()}-${String(next.getMonth() + 1).padStart(2, '0')}`);
  });
  sidebarEl.querySelectorAll<HTMLButtonElement>('[data-cal-day]').forEach((b) => {
    b.addEventListener('click', () => {
      state.calendarOpen = false;
      void loadDay(b.dataset.calDay!, true);
    });
  });

  sidebarEl.querySelectorAll<HTMLElement>('[data-item]').forEach((el) => {
    el.addEventListener('click', () => {
      const id = Number(el.dataset.item);
      const item = items.find((x) => x.id === id);
      if (!item) return;
      state.selectedItemId = id;
      mapCtrl?.highlightItem(id, true);
      renderSidebar();
      if (modalRoot) {
        clearModals();
        renderPlaceEditor(modalRoot, item, state.units, {
          onSaved: () => {
            clearModals();
            void loadDay(state.selectedDate, false);
          },
          onClose: clearModals,
        });
      }
    });
  });
}

function renderCalendarHtml(): string {
  const [y, m] = state.calendarMonth.split('-').map(Number);
  const firstDow = new Date(y, m - 1, 1).getDay();
  const daysInMonth = new Date(y, m, 0).getDate();
  const monthLabel = new Date(y, m - 1, 1).toLocaleDateString([], { month: 'long', year: 'numeric' });
  const dayStats = state.calendar?.days ?? {};

  const blanks = Array.from({ length: firstDow }, () => `<span></span>`).join('');
  const cells = Array.from({ length: daysInMonth }, (_, i) => {
    const d = i + 1;
    const iso = `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
    const hasData = (dayStats[iso]?.point_count ?? 0) > 0;
    const selected = iso === state.selectedDate;
    return `<button class="cal-day${hasData ? ' has-data' : ''}${selected ? ' selected' : ''}" data-cal-day="${iso}">${d}</button>`;
  }).join('');

  return `
    <div class="calendar-panel">
      <div class="cal-head">
        <button class="icon-btn" data-cal-prev style="width:28px;height:28px"><span class="ms">chevron_left</span></button>
        <span>${escapeHtml(monthLabel)}</span>
        <button class="icon-btn" data-cal-next style="width:28px;height:28px"><span class="ms">chevron_right</span></button>
      </div>
      <div class="cal-grid">
        <span class="cal-dow">Su</span><span class="cal-dow">Mo</span><span class="cal-dow">Tu</span>
        <span class="cal-dow">We</span><span class="cal-dow">Th</span><span class="cal-dow">Fr</span><span class="cal-dow">Sa</span>
        ${blanks}${cells}
      </div>
    </div>
  `;
}

if (getToken()) {
  void api.ping().then(() => bootMain()).catch(() => renderAuthScreen());
} else {
  renderAuthScreen();
}
