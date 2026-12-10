/**
 * Display longitude. The monitored area spans the 180 degree meridian (about 166E to 178W).
 * MapLibre draws longitudes above 180 east of the meridian, so western-hemisphere longitudes
 * are shifted by +360 for display only: an asset at -179.9 is drawn next to one at 179.9
 * instead of on the other side of the world. Stored data is never changed.
 */
export function displayLon(lon: number): number {
  return lon < 0 ? lon + 360 : lon;
}

export function unwrapRing(ring: number[][]): number[][] {
  return ring.map(([x, y]) => [displayLon(x), y]);
}

/** Track lines: also shift so a track crossing the meridian is drawn as one short line. */
export function trackLine(points: { lat: number; lon: number }[]): number[][] {
  return points.map((p) => [displayLon(p.lon), p.lat]);
}

export function formatUtc(iso: string | null | undefined): string {
  if (!iso) return '—';
  return iso.slice(11, 19) + ' UTC';
}

export function formatCoord(lat: number, lon: number): string {
  const ns = lat >= 0 ? 'N' : 'S';
  const ew = lon >= 0 ? 'E' : 'W';
  return `${Math.abs(lat).toFixed(4)}° ${ns}, ${Math.abs(lon).toFixed(4)}° ${ew}`;
}
