import { api, setToken, type TimelineItem, type Place } from '../api';
import { categoryIcon, escapeHtml, formatBytes, formatDuration } from '../format';

function createModal(root: HTMLElement, onClose: () => void): { overlay: HTMLElement; modal: HTMLElement } {
  const overlay = document.createElement('div');
  overlay.className = 'modal-backdrop';
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) onClose();
  });
  const modal = document.createElement('div');
  modal.className = 'modal-card wide';
  overlay.appendChild(modal);
  root.appendChild(overlay);
  return { overlay, modal };
}

export async function openPlacesModal(root: HTMLElement, onClose: () => void, onJump: (lat: number, lon: number) => void): Promise<void> {
  const { modal } = createModal(root, onClose);
  modal.innerHTML = `<div class="modal-head"><h3>Places</h3><button class="icon-btn" data-close><span class="ms">close</span></button></div><div class="modal-body"><p class="muted">Loading places…</p></div>`;
  modal.querySelector('[data-close]')?.addEventListener('click', onClose);

  let places: Place[] = [];
  const load = async (q = '') => {
    const res = await api.listPlaces(q);
    places = res.places ?? [];
    render();
  };

  const render = () => {
    const body = modal.querySelector('.modal-body')!;
    body.innerHTML = `
      <div class="places-toolbar">
        <input type="search" data-search placeholder="Search saved or visited places…" />
      </div>
      <div class="places-list">
        ${places.length === 0 ? `<p class="muted">No places saved yet.</p>` : places.map((p) => `
          <div class="place-item">
            <span class="badge-circle ${p.is_custom ? 'custom' : ''}"><span class="ms">${categoryIcon(p.custom_label || p.category)}</span></span>
            <div class="place-meta">
              <strong>${escapeHtml(p.name)} ${p.custom_label ? `<span class="tag">${escapeHtml(p.custom_label)}</span>` : ''}</strong>
              <small>${escapeHtml(p.address || p.category)} · ${p.visit_count ?? 0} visits${p.total_dwell_ms ? ` · ${escapeHtml(formatDuration(p.total_dwell_ms))}` : ''}</small>
            </div>
            <div class="place-actions">
              <button class="icon-btn" data-jump="${p.lat},${p.lon}" title="Show on map"><span class="ms">my_location</span></button>
              <button class="icon-btn" data-del="${p.id}" title="Delete"><span class="ms">delete</span></button>
            </div>
          </div>
        `).join('')}
      </div>
    `;
    const search = body.querySelector<HTMLInputElement>('[data-search]')!;
    let t: number | null = null;
    search.addEventListener('input', () => {
      if (t !== null) window.clearTimeout(t);
      t = window.setTimeout(() => load(search.value), 200);
    });
    body.querySelectorAll<HTMLButtonElement>('[data-jump]').forEach((b) => {
      b.addEventListener('click', () => {
        const [lat, lon] = b.dataset.jump!.split(',').map(Number);
        onJump(lat, lon);
        onClose();
      });
    });
    body.querySelectorAll<HTMLButtonElement>('[data-del]').forEach((b) => {
      b.addEventListener('click', async () => {
        await api.deletePlace(Number(b.dataset.del));
        await load(search.value);
      });
    });
  };

  await load();
}

export function openImportModal(root: HTMLElement, onImported: () => void, onClose: () => void): void {
  const { modal } = createModal(root, onClose);
  modal.innerHTML = `
    <div class="modal-head">
      <h3>Import & Export</h3>
      <button class="icon-btn" data-close><span class="ms">close</span></button>
    </div>
    <div class="modal-body">
      <div class="drop-zone" data-drop>
        <span class="ms large">upload_file</span>
        <strong>Drop Google Timeline JSON here</strong>
        <small>Supports Android <code>Timeline.json</code>, Takeout <code>Records.json</code>, and <code>Semantic Location History</code></small>
        <label class="pill-btn primary">
          <input type="file" accept=".json,application/json" hidden data-file />
          Choose JSON file
        </label>
      </div>
      <div class="import-status muted" data-status></div>
      <div class="export-row">
        <div class="section-label">Export location history</div>
        <div class="export-btns">
          <a class="pill-btn subtle" href="${api.exportUrl('gpx')}" download><span class="ms">download</span> Export GPX</a>
          <a class="pill-btn subtle" href="${api.exportUrl('geojson')}" download><span class="ms">data_object</span> Export GeoJSON</a>
        </div>
      </div>
    </div>
  `;
  modal.querySelector('[data-close]')?.addEventListener('click', onClose);
  const statusEl = modal.querySelector<HTMLElement>('[data-status]')!;
  const dropZone = modal.querySelector<HTMLElement>('[data-drop]')!;
  const fileInput = modal.querySelector<HTMLInputElement>('[data-file]')!;

  const handleFile = async (file: File) => {
    statusEl.textContent = `Importing ${file.name}…`;
    statusEl.className = 'import-status muted';
    try {
      const res = await api.importGoogle(file);
      statusEl.textContent = `Imported ${res.points_inserted.toLocaleString()} points (${res.points_deduped.toLocaleString()} duplicates skipped), ${res.visits_seeded} visits seeded, ${res.places_seeded} places cached [${res.format}].`;
      statusEl.className = 'import-status success';
      onImported();
    } catch (e) {
      statusEl.textContent = `Import failed: ${(e as Error).message}`;
      statusEl.className = 'import-status error';
    }
  };

  fileInput.addEventListener('change', () => {
    const f = fileInput.files?.[0];
    if (f) void handleFile(f);
  });
  dropZone.addEventListener('dragover', (e) => {
    e.preventDefault();
    dropZone.classList.add('dragover');
  });
  dropZone.addEventListener('dragleave', () => dropZone.classList.remove('dragover'));
  dropZone.addEventListener('drop', (e) => {
    e.preventDefault();
    dropZone.classList.remove('dragover');
    const f = e.dataTransfer?.files?.[0];
    if (f) void handleFile(f);
  });
}

export async function openSettingsModal(
  root: HTMLElement,
  onSettingsChanged: () => void,
  onLogout: () => void,
  onClose: () => void,
): Promise<void> {
  const { modal } = createModal(root, onClose);
  modal.innerHTML = `<div class="modal-head"><h3>Settings</h3><button class="icon-btn" data-close><span class="ms">close</span></button></div><div class="modal-body"><p class="muted">Loading…</p></div>`;
  modal.querySelector('[data-close]')?.addEventListener('click', onClose);

  const [st, ov] = await Promise.all([api.getSettings(), api.getOverview()]);
  const body = modal.querySelector('.modal-body')!;
  body.innerHTML = `
    <div class="stats-grid">
      <div class="stat-box"><strong>${ov.total_points.toLocaleString()}</strong><small>Points</small></div>
      <div class="stat-box"><strong>${ov.total_visits.toLocaleString()}</strong><small>Visits</small></div>
      <div class="stat-box"><strong>${ov.total_places.toLocaleString()}</strong><small>Places</small></div>
      <div class="stat-box"><strong>${formatBytes(ov.db_size_bytes)}</strong><small>SQLite DB</small></div>
    </div>

    ${ov.devices.length > 0 ? `
      <div class="section-label">Connected devices</div>
      <div class="device-list">
        ${ov.devices.map((d) => `
          <div class="device-row">
            <span class="ms">smartphone</span>
            <div>
              <strong>${escapeHtml(d.name || d.device_id)}</strong>
              <small>${d.point_count.toLocaleString()} pts${d.last_battery_pct != null ? ` · ${d.last_battery_pct}% battery` : ''}</small>
            </div>
          </div>
        `).join('')}
      </div>
    ` : ''}

    <div class="section-label">Preferences</div>
    <div class="form-grid">
      <label class="field">
        <span>Distance units</span>
        <select data-units>
          <option value="imperial" ${st.units === 'imperial' ? 'selected' : ''}>Imperial (mi / ft)</option>
          <option value="metric" ${st.units === 'metric' ? 'selected' : ''}>Metric (km / m)</option>
        </select>
      </label>
      <label class="field">
        <span>Minimum visit duration (min)</span>
        <input type="number" min="1" max="60" data-minvisit value="${st.min_visit_minutes}" />
      </label>
      <label class="field">
        <span>Fog-of-War clear radius (m)</span>
        <input type="number" min="20" max="2000" data-fogradius value="${st.fog_radius_m}" />
      </label>
    </div>

    <div class="section-label">Place lookup & road snapping (optional)</div>
    <label class="field">
      <span>Google Places API (New) key ${st.google_places_key_set ? '<em>(configured)</em>' : '<em>(using free OpenStreetMap)</em>'}</span>
      <input type="password" data-gkey placeholder="${st.google_places_key_set ? 'Leave blank to keep current key' : 'Optional API key'}" />
    </label>
    <label class="field">
      <span>OSRM server URL (optional road snapping)</span>
      <input type="url" data-osrm value="${escapeHtml(st.osrm_url)}" placeholder="https://router.project-osrm.org" />
    </label>
    <label class="check-row">
      <input type="checkbox" data-enrich ${st.auto_enrich_places ? 'checked' : ''} />
      <span>Automatically resolve business names for new visits</span>
    </label>

    <div class="maint-row">
      <button class="pill-btn subtle" data-recompute><span class="ms">refresh</span> Recompute Timeline</button>
      <button class="pill-btn subtle" data-vacuum><span class="ms">cleaning_services</span> Vacuum DB</button>
      <button class="pill-btn danger" data-logout><span class="ms">logout</span> Sign Out</button>
    </div>
    <div class="muted" data-msg></div>

    <div class="modal-foot">
      <span class="muted">Kuda v${escapeHtml(ov.server_version)}</span>
      <button class="pill-btn primary" data-save><span class="ms">check</span> Save Settings</button>
    </div>
  `;

  const msgEl = body.querySelector<HTMLElement>('[data-msg]')!;
  body.querySelector('[data-save]')?.addEventListener('click', async () => {
    const patch: Record<string, unknown> = {
      units: body.querySelector<HTMLSelectElement>('[data-units]')!.value,
      min_visit_minutes: Number(body.querySelector<HTMLInputElement>('[data-minvisit]')!.value),
      fog_radius_m: Number(body.querySelector<HTMLInputElement>('[data-fogradius]')!.value),
      osrm_url: body.querySelector<HTMLInputElement>('[data-osrm]')!.value.trim(),
      auto_enrich_places: body.querySelector<HTMLInputElement>('[data-enrich]')!.checked,
    };
    const gkey = body.querySelector<HTMLInputElement>('[data-gkey]')!.value.trim();
    if (gkey) patch.google_places_api_key = gkey;
    await api.patchSettings(patch);
    msgEl.textContent = 'Settings saved.';
    onSettingsChanged();
  });

  body.querySelector('[data-recompute]')?.addEventListener('click', async () => {
    const r = await api.recompute();
    msgEl.textContent = `Timeline recomputed (${r.visits_queued} visits queued for place lookup).`;
    onSettingsChanged();
  });

  body.querySelector('[data-vacuum]')?.addEventListener('click', async () => {
    const r = await api.vacuum();
    msgEl.textContent = `Vacuumed DB: ${formatBytes(r.before_bytes)} → ${formatBytes(r.after_bytes)}.`;
  });

  body.querySelector('[data-logout]')?.addEventListener('click', () => {
    setToken('');
    onLogout();
  });
}


export function openStartingPlaceModal(
  root: HTMLElement, move: TimelineItem, inferred: string | undefined,
  close: () => void, saved: () => void,
): void {
  const { modal } = createModal(root, close);
  modal.innerHTML = `
    <div class="modal-head"><h3>Edit starting place</h3>
      <button class="icon-btn" data-close aria-label="Close"><span class="ms">close</span></button>
    </div>
    <div class="modal-body">
      <label class="field"><span>Place name</span><input data-name required /></label>
      <p class="muted">Only changes the start of this trip.</p>
      <div class="candidate-list"></div><p role="status"></p>
    </div>
    <div class="modal-foot">
      <button class="pill-btn subtle" data-cancel>Cancel</button>
      <button class="pill-btn primary" data-save>Save</button>
    </div>`;
  const input = modal.querySelector<HTMLInputElement>('[data-name]')!;
  const list = modal.querySelector<HTMLElement>('.candidate-list')!;
  const status = modal.querySelector<HTMLElement>('[role=status]')!;
  const save = modal.querySelector<HTMLButtonElement>('[data-save]')!;
  input.value = move.place_name || inferred || '';
  input.focus();
  input.select();
  let selected: Place | undefined;
  let places: Place[] = [];
  function render() {
    const name = input.value.trim().toLowerCase();
    save.disabled = !name;
    const matches = (place: Place) => Number(place.name.toLowerCase().includes(name));
    const choices = [...places].sort((a, b) => matches(b) - matches(a)).slice(0, 5);
    list.innerHTML = choices.map(p => `
      <button class="candidate-row" data-id="${p.id}">
        <span class="ms">${selected === p ? 'check' : categoryIcon(p.custom_label || p.category)}</span>
        <span class="candidate-info"><strong>${escapeHtml(p.name)}</strong>
        <small>${escapeHtml(p.address || p.category)}</small></span>
      </button>`).join('');
  }
  render();
  const start = move.polyline?.[0] ?? move.snapped_polyline?.[0];
  api.listPlaces().then(res => {
    places = (res.places ?? []).filter(p => p.is_custom || p.visit_count);
    if (start) {
      const scale = Math.cos(start[1] * Math.PI / 180);
      const distance = (p: Place) => Math.hypot(p.lat - start[1], (p.lon - start[0]) * scale);
      places.sort((a, b) => distance(a) - distance(b));
    }
    if (!input.disabled) render();
  }).catch(() => { status.textContent = 'Couldn’t load places. You can still enter a name.'; });
  input.oninput = () => { selected = undefined; render(); };
  list.onclick = event => {
    const button = (event.target as Element).closest<HTMLButtonElement>('[data-id]');
    if (!button) return;
    selected = places.find(p => p.id === Number(button.dataset.id));
    if (selected) input.value = selected.name;
    render();
  };
  modal.querySelectorAll('button[data-close],button[data-cancel]').forEach(b => b.addEventListener('click', close));
  save.onclick = async () => {
    const name = input.value.trim();
    if (!name) return;
    const match = selected ?? places.find(p => p.name.toLowerCase() === name.toLowerCase());
    save.disabled = input.disabled = list.inert = true;
    try {
      await api.updateItem(move.id, match ? { place_id: match.id, user_confirmed: true }
        : { place_name: name, place_category: 'place', place_address: '', user_confirmed: true });
      if (modal.isConnected) saved();
    } catch {
      save.disabled = input.disabled = list.inert = false;
      status.textContent = 'Couldn’t save the starting place. Try again.';
    }
  };
}
