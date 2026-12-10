export type Role = 'INGEST' | 'OPERATOR' | 'SUPERVISOR';
export interface Session { token: string; username: string; role: Role }

export interface Asset {
  assetId: string; kind: string | null; reportId: string; observedAt: string;
  lat: number; lon: number; speedKn: number | null; headingDeg: number | null; source: string | null;
}
export type AlertStatus = 'OPEN' | 'CLAIMED' | 'RESOLVED';
export interface Alert {
  alertId: string; assetId: string; zoneId: string; status: AlertStatus; openedAt: string;
  triggerReportId: string; triggerObservedAt: string; claimedBy: string | null; claimedAt: string | null;
  resolvedBy: string | null; resolvedAt: string | null; resolutionNote: string | null; version: number;
}
export interface TrackPoint { reportId: string; observedAt: string; lat: number; lon: number; source: string | null }
export interface ZoneFeature {
  type: 'Feature';
  properties: { zoneId: string; name: string; class: 'RESTRICTED' | 'ADVISORY' };
  geometry: { type: 'MultiPolygon'; coordinates: number[][][][] };
}
export interface Occupancy { zoneId: string; name: string; zoneClass: string; assetIds: string[]; truncated: boolean }
