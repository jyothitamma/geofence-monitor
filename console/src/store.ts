import type { Alert, Asset } from './types';

/** Newer position wins: same rule as the server (observedAt, then reportId). */
export function isNewer(a: Pick<Asset, 'observedAt' | 'reportId'>, b: Pick<Asset, 'observedAt' | 'reportId'>): boolean {
  const ta = Date.parse(a.observedAt), tb = Date.parse(b.observedAt);
  return ta > tb || (ta === tb && a.reportId > b.reportId);
}

/**
 * Live data, kept OUTSIDE React state. Thousands of updates per second only change these maps;
 * the screen reads them at a steady rate (map every second, lists at most 4 times a second), so
 * the rate of updates does not decide the rate of rendering.
 *
 * Updates can arrive out of order (stream events before the snapshot finished loading, or after
 * a reconnect). Positions keep the newer report; alerts keep the higher version.
 */
export class LiveStore {
  readonly assets = new Map<string, Asset>();
  alerts = new Map<string, Alert>();
  version = 0;
  newAlerts = 0;
  private listeners = new Set<() => void>();
  private pending: number | undefined;

  subscribe = (f: () => void) => { this.listeners.add(f); return () => { this.listeners.delete(f); }; };
  getVersion = () => this.version;

  applyPositions(list: Asset[]) {
    for (const p of list) {
      const cur = this.assets.get(p.assetId);
      if (!cur || isNewer(p, cur)) this.assets.set(p.assetId, p);
    }
    this.changed();
  }

  applyAlerts(list: Alert[], countNew = true) {
    for (const a of list) {
      const cur = this.alerts.get(a.alertId);
      if (!cur || a.version >= cur.version) {
        if (!cur && countNew && a.status === 'OPEN') this.newAlerts++;
        this.alerts.set(a.alertId, a);
      }
    }
    this.changed();
  }

  /** A fresh snapshot replaces the alert list (alerts resolved while disconnected disappear). */
  loadSnapshot(assets: Asset[], activeAlerts: Alert[]) {
    this.applyPositions(assets);
    const next = new Map<string, Alert>();
    for (const a of activeAlerts) next.set(a.alertId, a);
    this.alerts = next;
    this.changed();
  }

  takeNewAlertCount(): number {
    const n = this.newAlerts;
    this.newAlerts = 0;
    return n;
  }

  private changed() {
    if (this.pending !== undefined) return;
    this.pending = window.setTimeout(() => {
      this.pending = undefined;
      this.version++;
      this.listeners.forEach((f) => f());
    }, 250);
  }
}
