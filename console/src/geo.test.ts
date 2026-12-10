import { describe, expect, it } from 'vitest';
import { displayLon, trackLine } from './geo';
import { isNewer } from './store';

describe('display longitude', () => {
  it('keeps eastern longitudes and shifts western ones past 180', () => {
    expect(displayLon(179.9)).toBe(179.9);
    expect(displayLon(-179.9)).toBeCloseTo(180.1);
  });
  it('draws a track across the meridian as a short line', () => {
    const line = trackLine([{ lat: 1, lon: 179.95 }, { lat: 1, lon: -179.95 }]);
    expect(Math.abs(line[1][0] - line[0][0])).toBeCloseTo(0.1);
  });
});

describe('newer position', () => {
  it('uses observedAt, then reportId, like the server', () => {
    const a = { observedAt: '2026-11-02T06:00:01.000Z', reportId: 'a' };
    const b = { observedAt: '2026-11-02T06:00:00.000Z', reportId: 'z' };
    expect(isNewer(a, b)).toBe(true);
    expect(isNewer({ ...b, reportId: 'zz' }, b)).toBe(true);
    expect(isNewer(b, a)).toBe(false);
  });
});
