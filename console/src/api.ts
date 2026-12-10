import type { Alert, Asset, Occupancy, Session, TrackPoint, ZoneFeature } from './types';

/** An error response from the API (application/problem+json). */
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string) { super(message); }
}

let onUnauthorized: () => void = () => {};
export function setUnauthorizedHandler(f: () => void) { onUnauthorized = f; }

export async function request<T>(session: Session | null, method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (session) headers.Authorization = `Bearer ${session.token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  let res: Response;
  try {
    res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(0, 'NETWORK', 'The server cannot be reached.');
  }
  if (res.ok) return (await res.json()) as T;
  let code = 'ERROR';
  let detail = `Request failed (${res.status}).`;
  try {
    const p = await res.json();
    code = p.code ?? code;
    detail = p.detail ?? detail;
  } catch { /* not JSON */ }
  if (res.status === 401 && session) onUnauthorized();
  throw new ApiError(res.status, code, detail);
}

export const api = {
  login: (username: string, password: string) =>
    request<{ accessToken: string; user: { username: string; role: Session['role'] } }>(null, 'POST', '/api/v1/auth/login', { username, password }),
  zones: (s: Session) => request<{ features: ZoneFeature[] }>(s, 'GET', '/api/v1/zones'),
  occupancy: (s: Session) => request<Occupancy[]>(s, 'GET', '/api/v1/zones/occupancy'),
  allAssets: (s: Session) => request<{ items: Asset[]; truncated: boolean }>(s, 'GET', '/api/v1/assets?bbox=-180,-90,180,90&limit=5000'),
  asset: (s: Session, id: string) => request<Asset>(s, 'GET', `/api/v1/assets/${encodeURIComponent(id)}`),
  track: (s: Session, id: string, from: string) =>
    request<{ items: TrackPoint[]; truncated: boolean }>(s, 'GET',
      `/api/v1/assets/${encodeURIComponent(id)}/track?from=${encodeURIComponent(from)}&limit=500`),
  claim: (s: Session, id: string) => request<Alert>(s, 'POST', `/api/v1/alerts/${encodeURIComponent(id)}/claim`),
  release: (s: Session, id: string) => request<Alert>(s, 'POST', `/api/v1/alerts/${encodeURIComponent(id)}/release`),
  resolve: (s: Session, id: string, note: string) =>
    request<Alert>(s, 'POST', `/api/v1/alerts/${encodeURIComponent(id)}/resolve`, { note }),

  /** All OPEN and CLAIMED alerts, following the cursor (bounded: at most 50 pages). */
  async activeAlerts(s: Session): Promise<Alert[]> {
    const out: Alert[] = [];
    for (const status of ['OPEN', 'CLAIMED']) {
      let cursor: string | null = null;
      for (let page = 0; page < 50; page++) {
        const q: string = `/api/v1/alerts?status=${status}&limit=500${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`;
        const r: { items: Alert[]; nextCursor: string | null } = await request(s, 'GET', q);
        out.push(...r.items);
        cursor = r.nextCursor;
        if (!cursor) break;
      }
    }
    return out;
  },
};
