import test from 'node:test';
import assert from 'node:assert/strict';
import { dayFlight } from '../src/map/dayFlight.ts';

test('flight stays continuous and lands exactly at every scale', () => {
  for (const [distance, from, to] of [[0, 12, 12], [0, 15, 4], [0.001, 12, 14], [0.45, 16, 15]]) {
    const { sample } = dayFlight(distance, from, to, 480);
    assert.equal(sample(0).progress, 0);
    assert.equal(sample(820).progress, 1);
    assert.ok(Math.abs(sample(0).zoom - from) < 1e-9);
    assert.ok(Math.abs(sample(820).zoom - to) < 1e-9);
    for (let ms = 1; ms <= 820; ms++) {
      const prev = sample(ms - 1);
      const { progress, zoom } = sample(ms);
      assert.ok(Math.abs(zoom - prev.zoom) < 0.15);
      assert.ok(Math.abs(progress - prev.progress) < 0.06);
    }
  }
});

test('anticipation and settle are bounded in screen pixels', () => {
  assert.ok(dayFlight(0, 12, 12, 480).negligible);
  for (const distance of [0.00001, 0.0003, 0.45]) {
    const { sample } = dayFlight(distance, 14, 14, 480);
    assert.ok(sample(80).progress < 0);
    assert.ok(sample(690).progress > 1);
    for (let ms = 0; ms <= 820; ms++) {
      const { progress, zoom } = sample(ms);
      const px = distance * 512 * 2 ** zoom;
      assert.ok(progress * px >= -6.00001 && (progress - 1) * px <= 9.00001);
    }
  }
});
