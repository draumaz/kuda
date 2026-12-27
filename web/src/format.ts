export function todayIso(): string {
  const d = new Date();
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

export function addDays(iso: string, delta: number): string {
  const [y, m, d] = iso.split('-').map(Number);
  const dt = new Date(y, m - 1, d + delta);
  return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`;
}

export function formatTime(ms: number): string {
  return new Date(ms).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
}

export function formatDuration(ms: number): string {
  const totalMin = Math.max(1, Math.round(ms / 60000));
  if (totalMin < 60) return `${totalMin} min`;
  const h = Math.floor(totalMin / 60);
  const m = totalMin % 60;
  return m === 0 ? `${h} hr` : `${h} hr ${m} min`;
}

export function formatDistance(meters: number, units: 'metric' | 'imperial'): string {
  if (units === 'imperial') {
    const miles = meters / 1609.344;
    if (miles < 0.2) return `${Math.round(meters * 3.28084)} ft`;
    return `${miles.toFixed(miles >= 10 ? 1 : 2)} mi`;
  }
  if (meters < 1000) return `${Math.round(meters)} m`;
  const km = meters / 1000;
  return `${km.toFixed(km >= 10 ? 1 : 2)} km`;
}

export function formatDateHeading(iso: string): string {
  if (iso === todayIso()) return 'Today';
  if (iso === addDays(todayIso(), -1)) return 'Yesterday';
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString([], {
    weekday: 'short',
    month: 'short',
    day: 'numeric',
    year: y !== new Date().getFullYear() ? 'numeric' : undefined,
  });
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export function escapeHtml(str: string): string {
  return str
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function categoryIcon(cat?: string): string {
  const c = (cat ?? '').toLowerCase();
  if (c === 'home') return 'home';
  if (c === 'work' || c.includes('office')) return 'work';
  if (c.includes('cafe') || c.includes('coffee')) return 'local_cafe';
  if (c.includes('restaurant') || c.includes('fast_food')) return 'restaurant';
  if (c.includes('bar') || c.includes('pub')) return 'local_bar';
  if (c.includes('grocery') || c.includes('supermarket') || c.includes('shop')) return 'shopping_bag';
  if (c.includes('gym') || c.includes('fitness')) return 'fitness_center';
  if (c.includes('hospital') || c.includes('clinic') || c.includes('pharmacy') || c.includes('health')) return 'local_hospital';
  if (c.includes('school') || c.includes('university')) return 'school';
  if (c.includes('park') || c.includes('leisure')) return 'park';
  if (c.includes('airport')) return 'flight';
  if (c.includes('fuel')) return 'local_gas_station';
  if (c.includes('hotel') || c.includes('tourism')) return 'hotel';
  if (c.includes('station')) return 'train';
  return 'location_on';
}

export function modeMeta(mode?: string): { label: string; icon: string; color: string; dashed: boolean } {
  switch ((mode ?? '').toLowerCase()) {
    case 'walking':
      return { label: 'Walking', icon: 'directions_walk', color: '#2dd4bf', dashed: true };
    case 'cycling':
      return { label: 'Cycling', icon: 'directions_bike', color: '#f59e0b', dashed: false };
    case 'transit':
      return { label: 'Transit', icon: 'directions_transit', color: '#a855f7', dashed: false };
    case 'flying':
      return { label: 'Flying', icon: 'flight', color: '#fb7185', dashed: true };
    case 'driving':
      return { label: 'Driving', icon: 'directions_car', color: '#4285f4', dashed: false };
    default:
      return { label: 'Moving', icon: 'route', color: '#64748b', dashed: false };
  }
}
