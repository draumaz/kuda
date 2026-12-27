import test from 'node:test';
import assert from 'node:assert/strict';
import { collapseVisits } from '../src/collapseVisits.ts';

const min = 60000;
const home = { id: 1, kind: 'visit', place_name: 'Home', place_address: 'A', start_ms: 0, end_ms: 162 * min };
const next = { ...home, id: 2, start_ms: 170 * min, end_ms: 196 * min, user_confirmed: true };
const collapse = (...items) => collapseVisits({ items, summary: { visit_count: items.length } });

test('one confirmed visit across an eight-minute gap, both originals editable', () => {
  const day = collapse(home, next);
  assert.equal(day.summary.visit_count, 1);
  assert.deepEqual(day.items, [{ ...next, start_ms: 0, visitParts: [home, next] }]);
});

test('same place ID groups chains, overlaps never shorten a stay', () => {
  const first = { ...home, place_id: 42 };
  const second = { ...next, place_id: 42, place_name: 'New name' };
  const day = collapse(first, second, { ...second, id: 3, end_ms: 180 * min });
  assert.equal(day.items[0].visitParts.length, 3);
  assert.equal(day.items[0].end_ms, next.end_ms);
});

test('movement, uncertain identity and long gaps break groups', () => {
  assert.equal(collapse(home, { kind: 'move' }, next).items.length, 3);
  for (const change of [{ place_address: '' }, { place_address: 'B' }, { start_ms: 178 * min }]) {
    assert.equal(collapse(home, { ...next, ...change }).items.length, 2);
  }
});

test('confirmed overnight stay spans a 54-minute gap, but not a trip or a gap over an hour', () => {
  const evening = { ...home, user_confirmed: true };
  const overnight = { ...next, start_ms: 216 * min, end_ms: 583 * min };
  const day = collapse(evening, overnight);
  assert.equal(day.summary.visit_count, 1);
  assert.deepEqual(day.items[0].visitParts, [evening, overnight]);
  assert.equal(day.items[0].end_ms, overnight.end_ms);
  assert.equal(collapse(evening, { ...overnight, start_ms: 223 * min }).items.length, 2);
  assert.equal(collapse(evening, { ...overnight, place_address: 'B' }).items.length, 2);
  assert.equal(collapse(evening, { kind: 'move' }, overnight).items.length, 3);
});
