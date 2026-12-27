import type { DayTimelineResponse, TimelineItem } from './api';

const MAX_GAP_MS = 15 * 60 * 1000;
const CONFIRMED_GAP_MS = 60 * 60 * 1000;

function samePlace(a: TimelineItem, b: TimelineItem): boolean {
  if (a.place_id && a.place_id > 0 && a.place_id === b.place_id) return true;
  const name = a.place_name?.trim().toLowerCase();
  const address = a.place_address?.trim().toLowerCase();
  return !!name && !!address && name === b.place_name?.trim().toLowerCase()
    && address === b.place_address?.trim().toLowerCase();
}

// Keep the original segments available for individual edits.
export function collapseVisits(day: DayTimelineResponse): DayTimelineResponse {
  const rows: TimelineItem[] = [];
  const { items } = day;
  let index = 0;
  while (index < items.length) {
    const first = items[index++];
    if (first.kind !== 'visit') {
      rows.push(first);
      continue;
    }
    const start = index - 1;
    let latest = first;
    while (index < items.length) {
      const next = items[index];
      if (next.kind !== 'visit' || !samePlace(first, next)) break;
      const maxGap = latest.user_confirmed && next.user_confirmed ? CONFIRMED_GAP_MS : MAX_GAP_MS;
      if (next.start_ms - latest.end_ms > maxGap) break;
      if (next.end_ms > latest.end_ms) latest = next;
      index++;
    }
    if (index === start + 1) {
      rows.push(first);
    } else {
      const parts = items.slice(start, index);
      const place = parts.find(it => it.user_confirmed) ?? first;
      rows.push({ ...place, start_ms: first.start_ms, end_ms: latest.end_ms, visitParts: parts });
    }
  }
  const visit_count = rows.filter(it => it.kind === 'visit').length;
  return { ...day, items: rows, summary: { ...day.summary, visit_count } };
}
