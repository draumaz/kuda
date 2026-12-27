import { api, type TimelineItem } from '../api';
import { categoryIcon, escapeHtml, formatDistance, formatTime, modeMeta } from '../format';

export interface PlaceEditorCallbacks {
  onSaved: () => void;
  onClose: () => void;
}

interface PendingRenamePayload {
  place_id?: number;
  place_name: string;
  place_category?: string;
  place_address: string;
  user_confirmed: boolean;
  custom_label?: string;
  radius_m: number;
  isHomeOrWork: boolean;
}

function showStickyPrompt(
  root: HTMLElement,
  payload: PendingRenamePayload,
  onCommit: (saveAsCustom: boolean, applyRetroactive: boolean) => Promise<void>,
  onCancel: () => void,
): void {
  const overlay = document.createElement('div');
  overlay.className = 'modal-backdrop';
  overlay.style.zIndex = '50';

  const card = document.createElement('div');
  card.className = 'modal-card';
  const escName = escapeHtml(payload.place_name);

  card.innerHTML = `
    <div class="modal-head">
      <h3>Remember "${escName}"?</h3>
      <button class="icon-btn" data-dismiss aria-label="Close"><span class="ms">close</span></button>
    </div>
    <div class="modal-body">
      <p class="muted">Choose how Kuda should apply this location name.</p>
      <label class="check-row">
        <input type="checkbox" data-sticky />
        <span>Always use <strong>"${escName}"</strong> for this location</span>
      </label>
      <label class="check-row">
        <input type="checkbox" data-retro />
        <span>Also apply retroactively to past visits here</span>
      </label>
    </div>
    <div class="modal-foot">
      <button class="pill-btn subtle" data-secondary>${payload.isHomeOrWork ? 'Cancel' : 'This visit only'}</button>
      <button class="pill-btn primary" data-apply><span class="ms">check</span> Apply</button>
    </div>
  `;

  const stickyBox = card.querySelector<HTMLInputElement>('[data-sticky]')!;
  const retroBox = card.querySelector<HTMLInputElement>('[data-retro]')!;

  const closePrompt = () => overlay.remove();

  card.querySelector('[data-dismiss]')?.addEventListener('click', () => {
    closePrompt();
    onCancel();
  });

  card.querySelector('[data-secondary]')?.addEventListener('click', async () => {
    closePrompt();
    if (payload.isHomeOrWork) {
      onCancel();
    } else {
      await onCommit(false, false);
    }
  });

  card.querySelector('[data-apply]')?.addEventListener('click', async () => {
    closePrompt();
    await onCommit(stickyBox.checked, retroBox.checked);
  });

  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) {
      closePrompt();
      onCancel();
    }
  });

  overlay.appendChild(card);
  root.appendChild(overlay);
}

export function renderPlaceEditor(
  root: HTMLElement,
  item: TimelineItem,
  units: 'metric' | 'imperial',
  cb: PlaceEditorCallbacks,
): void {
  const parts = item.visitParts;
  if (parts?.length) {
    root.innerHTML = `
      <div class="modal-backdrop">
        <div class="modal-card" role="dialog" aria-label="Choose a visit to edit">
          <div class="modal-head">
            <h3>Choose a visit to edit</h3>
            <button class="icon-btn" data-dismiss aria-label="Close"><span class="ms">close</span></button>
          </div>
          <div class="modal-body">
            ${parts.map((part, i) => `
              <button class="pill-btn subtle" data-part="${i}">
                ${escapeHtml(formatTime(part.start_ms))} – ${escapeHtml(formatTime(part.end_ms))}
              </button>`).join('')}
          </div>
        </div>
      </div>`;
    root.querySelector('[data-dismiss]')?.addEventListener('click', cb.onClose);
    root.querySelectorAll<HTMLButtonElement>('[data-part]').forEach(button => {
      button.onclick = () => {
        root.replaceChildren();
        renderPlaceEditor(root, parts[Number(button.dataset.part)], units, cb);
      };
    });
    return;
  }
  const isVisit = item.kind === 'visit';
  const overlay = document.createElement('div');
  overlay.className = 'modal-backdrop';
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) cb.onClose();
  });

  const modal = document.createElement('div');
  modal.className = 'modal-card';

  if (isVisit) {
    let candidates = item.candidates ?? [];
    modal.innerHTML = `
      <div class="modal-head">
        <div class="modal-title-row">
          <span class="badge-circle"><span class="ms">${categoryIcon(item.place_category)}</span></span>
          <div>
            <h3>Edit Visit</h3>
            <p class="muted">${escapeHtml(formatTime(item.start_ms))} – ${escapeHtml(formatTime(item.end_ms))}</p>
          </div>
        </div>
        <button class="icon-btn" data-close aria-label="Close"><span class="ms">close</span></button>
      </div>
      <div class="modal-body">
        <label class="field">
          <span>Place name</span>
          <input type="text" data-name value="${escapeHtml(item.place_name ?? '')}" placeholder="e.g. Blue Bottle Coffee" />
        </label>
        <label class="field">
          <span>Address</span>
          <input type="text" data-address value="${escapeHtml(item.place_address ?? '')}" placeholder="Street address" />
        </label>
        <div class="quick-labels">
          <button class="pill-btn subtle" data-preset="home"><span class="ms">home</span> Save as Home</button>
          <button class="pill-btn subtle" data-preset="work"><span class="ms">work</span> Save as Work</button>
          <button class="pill-btn subtle" data-refresh><span class="ms">travel_explore</span> Re-lookup POI</button>
        </div>
        <div class="candidates-section" hidden>
          <div class="section-label" role="status"></div>
          <div class="candidate-list"></div>
        </div>
      </div>
      <div class="modal-foot">
        <button class="pill-btn danger" data-delete><span class="ms">delete</span> Delete</button>
        <div class="foot-right">
          <button class="pill-btn subtle" data-close>Cancel</button>
          <button class="pill-btn primary" data-save><span class="ms">check</span> Confirm Visit</button>
        </div>
      </div>
    `;

    const nameInput = modal.querySelector<HTMLInputElement>('[data-name]')!;
    const addrInput = modal.querySelector<HTMLInputElement>('[data-address]')!;
    let nameTyped = false;
    nameInput.addEventListener('input', () => { nameTyped = true; });
    let selectedPlaceId: number | undefined = item.place_id;

    const commitPatch = async (p: PendingRenamePayload, saveAsCustom: boolean, applyRetroactive: boolean) => {
      await api.updateItem(item.id, {
        place_id: p.place_id,
        place_name: p.place_name,
        place_category: p.place_category,
        place_address: p.place_address,
        user_confirmed: true,
        save_as_custom: saveAsCustom,
        apply_retroactive: applyRetroactive,
        custom_label: p.custom_label ?? '',
        radius_m: p.radius_m,
      });
      cb.onSaved();
    };

    const section = modal.querySelector<HTMLElement>('.candidates-section')!;
    const status = section.querySelector<HTMLElement>('[role="status"]')!;
    const list = section.querySelector<HTMLElement>('.candidate-list')!;
    const showCandidates = (animate: boolean) => {
      const oldHeight = list.offsetHeight;
      section.hidden = !animate && !candidates.length;
      status.textContent = candidates.length ? 'Nearby places' : 'No nearby places found';
      list.innerHTML = candidates.map((c, idx) => `
        <button class="candidate-row" data-cand="${idx}" style="--delay:${Math.min(idx, 4) * 45}ms">
          <span class="ms">${categoryIcon(c.category)}</span>
          <span class="candidate-info">
            <strong>${escapeHtml(c.name)}</strong>
            <small>${escapeHtml(c.address || c.category)} · ${escapeHtml(formatDistance(c.distance_m, units))}</small>
          </span>
        </button>
      `).join('');
      list.scrollTop = 0;
      if (animate && oldHeight !== list.offsetHeight && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
        list.animate([{ height: oldHeight + 'px' }, { height: list.offsetHeight + 'px' }],
          { duration: 340, easing: 'cubic-bezier(.2, 0, 0, 1)' });
      }
    };
    showCandidates(false);
    list.addEventListener('click', (event) => {
      const button = (event.target as Element).closest<HTMLButtonElement>('[data-cand]');
      if (!button) return;
      const c = candidates[Number(button.dataset.cand)];
      if (!c) return;
      nameTyped = false;
      nameInput.value = c.name;
      addrInput.value = c.address ?? '';
      selectedPlaceId = c.place_id;
    });

    modal.querySelectorAll<HTMLButtonElement>('[data-preset]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const preset = btn.dataset.preset!;
        const label = preset === 'home' ? 'Home' : 'Work';
        const pending: PendingRenamePayload = {
          place_name: nameInput.value.trim() || label,
          place_category: preset,
          place_address: addrInput.value.trim(),
          user_confirmed: true,
          custom_label: preset,
          radius_m: 100,
          isHomeOrWork: true,
        };
        showStickyPrompt(
          root,
          pending,
          (sticky, retro) => commitPatch(pending, sticky, retro),
          () => { /* stay in editor */ },
        );
      });
    });

    modal.querySelector<HTMLButtonElement>('[data-refresh]')?.addEventListener('click', async (ev) => {
      const btn = ev.currentTarget as HTMLButtonElement;
      btn.disabled = true;
      btn.setAttribute('aria-busy', 'true');
      section.hidden = false;
      section.classList.remove('revealed', 'failed');
      list.inert = true;
      status.textContent = 'Looking up nearby places…';
      try {
        const name = nameInput.value.trim();
        const query = nameTyped && name && name !== (item.place_name ?? '').trim() ? name : undefined;
        const refreshed = await api.refreshPlace(item.id, query);
        if (!overlay.isConnected) return;
        if (!query && nameInput.value === (item.place_name ?? '') && addrInput.value === (item.place_address ?? '')) {
          nameInput.value = refreshed.place_name ?? '';
          addrInput.value = refreshed.place_address ?? '';
          selectedPlaceId = refreshed.place_id;
        }
        if (!query) item = refreshed;
        candidates = refreshed.candidates ?? [];
        section.classList.add('revealed');
        showCandidates(true);
      } catch {
        section.classList.add('failed');
        status.textContent = 'Couldn’t look up places. Try again.';
      } finally {
        list.inert = false;
        btn.removeAttribute('aria-busy');
        btn.disabled = false;
      }
    });

    modal.querySelector<HTMLButtonElement>('[data-save]')?.addEventListener('click', async () => {
      const newName = nameInput.value.trim();
      const origName = (item.place_name ?? '').trim();
      const pending: PendingRenamePayload = {
        place_id: selectedPlaceId,
        place_name: newName,
        place_address: addrInput.value.trim(),
        user_confirmed: true,
        radius_m: 80,
        isHomeOrWork: false,
      };
      if (newName && newName !== origName) {
        showStickyPrompt(
          root,
          pending,
          (sticky, retro) => commitPatch(pending, sticky, retro),
          () => { /* stay in editor */ },
        );
      } else {
        await commitPatch(pending, false, false);
      }
    });
  } else {
    const modes = ['driving', 'walking', 'cycling', 'transit', 'flying'];
    modal.innerHTML = `
      <div class="modal-head">
        <div class="modal-title-row">
          <span class="badge-circle"><span class="ms">${modeMeta(item.activity_mode).icon}</span></span>
          <div>
            <h3>Edit Activity</h3>
            <p class="muted">${escapeHtml(formatTime(item.start_ms))} – ${escapeHtml(formatTime(item.end_ms))} · ${escapeHtml(formatDistance(item.distance_m, units))}</p>
          </div>
        </div>
        <button class="icon-btn" data-close aria-label="Close"><span class="ms">close</span></button>
      </div>
      <div class="modal-body">
        <div class="section-label">Travel mode</div>
        <div class="mode-grid">
          ${modes.map((m) => {
            const meta = modeMeta(m);
            const active = (item.activity_mode ?? '').toLowerCase() === m;
            return `<button class="mode-chip${active ? ' active' : ''}" data-mode="${m}" style="--mc:${meta.color}">
              <span class="ms">${meta.icon}</span> ${meta.label}
            </button>`;
          }).join('')}
        </div>
      </div>
      <div class="modal-foot">
        <button class="pill-btn danger" data-delete><span class="ms">delete</span> Delete</button>
        <div class="foot-right">
          <button class="pill-btn subtle" data-close>Close</button>
        </div>
      </div>
    `;

    modal.querySelectorAll<HTMLButtonElement>('[data-mode]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        await api.updateItem(item.id, { activity_mode: btn.dataset.mode, user_confirmed: true });
        cb.onSaved();
      });
    });
  }

  modal.querySelectorAll('[data-close]').forEach((b) => b.addEventListener('click', () => cb.onClose()));
  modal.querySelector<HTMLButtonElement>('[data-delete]')?.addEventListener('click', async () => {
    await api.deleteItem(item.id);
    cb.onSaved();
  });

  overlay.appendChild(modal);
  root.appendChild(overlay);
}
