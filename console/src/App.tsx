import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { api } from './api';
import { LiveStore } from './store';
import { startLiveLink, type LinkState } from './stream';
import type { Asset, Session, TrackPoint, ZoneFeature } from './types';
import { Login } from './components/Login';
import { MapView } from './components/MapView';
import { AlertPanel } from './components/AlertPanel';
import { AssetPanel, AssetSearch } from './components/AssetPanel';
import { ZoneTable } from './components/ZoneTable';

const SESSION_KEY = 'zone-monitor-session';

/** Exact id, or a short form: "42", "AST-42", "ast-0042" all mean AST-00042. */
export function resolveAssetId(input: string, store: { assets: Map<string, unknown> }): string | null {
  const id = input.trim().toUpperCase();
  if (store.assets.has(id)) return id;
  const m = /^(?:AST-?)?0*(\d{1,5})$/.exec(id);
  if (m) {
    const padded = `AST-${m[1].padStart(5, '0')}`;
    if (store.assets.has(padded)) return padded;
  }
  return null;
}

function loadSession(): Session | null {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY);   // per tab, gone when the tab closes
    return raw ? (JSON.parse(raw) as Session) : null;
  } catch {
    return null;
  }
}

export default function App() {
  const [session, setSession] = useState<Session | null>(loadSession);
  const [notice, setNotice] = useState<string | undefined>();

  const login = (s: Session) => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(s));
    setNotice(undefined);
    setSession(s);
  };
  const logout = useCallback((message?: string) => {
    sessionStorage.removeItem(SESSION_KEY);
    setNotice(message);
    setSession(null);
  }, []);

  if (!session) return <Login onLogin={login} notice={notice} />;
  return <Console key={session.token} session={session} onLogout={logout} />;
}

function LinkBadge({ state }: { state: LinkState }) {
  const [, tick] = useState(0);
  useEffect(() => {
    const t = window.setInterval(() => tick((n) => n + 1), 1000);
    return () => window.clearInterval(t);
  }, []);
  if (state.kind === 'live') return <span className="badge live">● Live</span>;
  if (state.kind === 'connecting') return <span className="badge connecting">Connecting…</span>;
  const secs = Math.round((Date.now() - state.since.getTime()) / 1000);
  return (
    <span className="badge down">
      Live updates interrupted for {secs}s — data on screen may be out of date. Reconnecting automatically.
    </span>
  );
}

function Console({ session, onLogout }: { session: Session; onLogout: (m?: string) => void }) {
  const store = useMemo(() => new LiveStore(), []);
  const [link, setLink] = useState<LinkState>({ kind: 'connecting' });
  const [zones, setZones] = useState<ZoneFeature[]>([]);
  const [selected, setSelected] = useState<string | null>(null);
  const [asset, setAsset] = useState<Asset | null>(null);
  const [track, setTrack] = useState<TrackPoint[]>([]);
  const [focus, setFocus] = useState<{ lat: number; lon: number; seq: number } | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const focusSeq = useRef(0);

  useEffect(() => startLiveLink(session, store, setLink,
    () => onLogout('Your session has ended. Please sign in again.')), [session, store, onLogout]);

  useEffect(() => { api.zones(session).then((z) => setZones(z.features)).catch(() => undefined); }, [session]);

  // Screen-reader announcements are grouped: at most one every 5 seconds, so a burst of alerts
  // is one sentence ("7 new alerts") instead of seven interruptions.
  useEffect(() => {
    const t = window.setInterval(() => {
      const n = store.takeNewAlertCount();
      if (n > 0) setAnnouncement(n === 1 ? '1 new alert' : `${n} new alerts`);
    }, 5000);
    return () => window.clearInterval(t);
  }, [store]);

  // Details and recent track of the selected asset, refreshed while it is selected.
  useEffect(() => {
    if (!selected) { setAsset(null); setTrack([]); return; }
    let stop = false;
    const load = async () => {
      try {
        const a = await api.asset(session, selected);
        const from = new Date(Date.parse(a.observedAt) - 30 * 60_000).toISOString();
        const t = await api.track(session, selected, from);
        if (!stop) { setAsset(a); setTrack(t.items); }
      } catch { /* keep the last values */ }
    };
    void load();
    const timer = window.setInterval(load, 3000);
    return () => { stop = true; window.clearInterval(timer); };
  }, [selected, session]);

  const show = useCallback((assetId: string) => {
    const a = store.assets.get(assetId);
    setSelected(assetId);
    if (a) setFocus({ lat: a.lat, lon: a.lon, seq: ++focusSeq.current });
  }, [store]);

  const zoneNames = useMemo(() => new Map(zones.map((z) => [z.properties.zoneId, `${z.properties.zoneId} ${z.properties.name}`])), [zones]);

  return (
    <div className="app">
      <header>
        <h1>Zone monitor</h1>
        <div aria-live="polite"><LinkBadge state={link} /></div>
        <AssetSearch onFind={(id) => {
          const found = resolveAssetId(id, store);
          if (found) show(found);
          return found !== null;
        }} />
        <span className="user">{session.username} ({session.role.toLowerCase()})</span>
        <button onClick={() => onLogout()}>Sign out</button>
      </header>
      <div className="sr-only" aria-live="polite" aria-atomic="true">{announcement}</div>
      <main className="layout">
        <MapView store={store} zones={zones} selected={selected} track={track} focus={focus} onSelect={show} />
        <aside className="side">
          {asset && <AssetPanel asset={asset} track={track} onClose={() => setSelected(null)} />}
          <AlertPanel store={store} session={session} zoneNames={zoneNames} onShow={show} />
          <ZoneTable session={session} onShow={show} />
        </aside>
      </main>
      <footer className="legend" aria-label="Map legend">
        <span><i className="sw restricted" /> Restricted zone (solid border)</span>
        <span><i className="sw advisory" /> Advisory zone (dashed border)</span>
        <span><i className="dot surface" /> Surface asset</span>
        <span><i className="dot air" /> Air asset</span>
        <span><i className="dot alert" /> Asset with an active alert (larger)</span>
      </footer>
    </div>
  );
}
