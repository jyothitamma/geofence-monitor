import { useState, useSyncExternalStore } from 'react';
import { api, ApiError } from '../api';
import type { LiveStore } from '../store';
import type { Alert, Session } from '../types';
import { formatUtc } from '../geo';

type Filter = 'OPEN' | 'CLAIMED' | 'MINE';
const MAX_ROWS = 200;

/** Turns an API error into a sentence an operator can act on. */
function explain(err: unknown): string {
  if (err instanceof ApiError) {
    switch (err.code) {
      case 'ALERT_ALREADY_CLAIMED': return `Someone else got there first: ${err.message.replace('this alert is already claimed by ', 'already claimed by ')}.`;
      case 'NOT_ALERT_OWNER': return 'Another operator owns this alert. Only they or a supervisor can change it.';
      case 'INVALID_STATE': return `Not possible now: ${err.message}.`;
      case 'VALIDATION_FAILED': return err.message;
      case 'NETWORK': return 'The server cannot be reached. Nothing was changed; try again.';
      default: return `The server refused this (${err.code}). Quote request time ${new Date().toISOString()} to support.`;
    }
  }
  return 'Something went wrong. Nothing was changed.';
}

export function AlertPanel({ store, session, zoneNames, onShow }: {
  store: LiveStore; session: Session; zoneNames: Map<string, string>; onShow: (assetId: string) => void;
}) {
  useSyncExternalStore(store.subscribe, store.getVersion);
  const [filter, setFilter] = useState<Filter>('OPEN');
  const [busy, setBusy] = useState<string | null>(null);
  // Result of the last action. Shown at the top of the panel, not on the row: after a claim the row
  // moves to another list (Open -> Claimed), and a message on it would disappear with it.
  const [outcome, setOutcome] = useState<{ text: string; ok: boolean } | null>(null);
  const [resolving, setResolving] = useState<string | null>(null);
  const [note, setNote] = useState('');

  const all = [...store.alerts.values()].filter((a) => a.status !== 'RESOLVED');
  const counts = { OPEN: 0, CLAIMED: 0, MINE: 0 };
  for (const a of all) {
    if (a.status === 'OPEN') counts.OPEN++;
    if (a.status === 'CLAIMED') counts.CLAIMED++;
    if (a.claimedBy === session.username) counts.MINE++;
  }
  const shown = all
    .filter((a) => (filter === 'MINE' ? a.claimedBy === session.username : a.status === filter))
    .sort((a, b) => Number(a.alertId) - Number(b.alertId));

  async function act(a: Alert, action: () => Promise<Alert>, done: string) {
    setBusy(a.alertId);
    try {
      const updated = await action();
      store.applyAlerts([updated], false);
      setOutcome({ text: `Alert #${a.alertId} (${a.assetId}): ${done}`, ok: true });
      setResolving(null);
      setNote('');
    } catch (err) {
      setOutcome({ text: `Alert #${a.alertId} (${a.assetId}): ${explain(err)}`, ok: false });
    } finally {
      setBusy(null);
    }
  }

  const supervisor = session.role === 'SUPERVISOR';
  return (
    <section className="panel alerts" aria-labelledby="alerts-title">
      <h2 id="alerts-title">Alerts</h2>
      <div role="group" aria-label="Show alerts" className="filters">
        {(['OPEN', 'CLAIMED', 'MINE'] as Filter[]).map((f) => (
          <button key={f} aria-pressed={filter === f} onClick={() => setFilter(f)}>
            {f === 'MINE' ? 'Mine' : f === 'OPEN' ? 'Open' : 'Claimed'} ({counts[f]})
          </button>
        ))}
      </div>
      <p className={`outcome ${outcome?.ok ? 'ok' : 'bad'}`} role="status" aria-live="polite">{outcome?.text ?? ''}</p>
      {shown.length === 0 && <p className="empty">No alerts here.</p>}
      {shown.length > MAX_ROWS && <p className="note">Showing the oldest {MAX_ROWS} of {shown.length}.</p>}
      <ul className="alert-list">
        {shown.slice(0, MAX_ROWS).map((a) => {
          const mine = a.claimedBy === session.username;
          const zone = zoneNames.get(a.zoneId) ?? a.zoneId;
          return (
            <li key={a.alertId} className={`alert ${a.status.toLowerCase()}`}>
              <div className="alert-head">
                <strong>{a.assetId}</strong> entered <strong>{zone}</strong>
              </div>
              <div className="alert-meta">
                <span>#{a.alertId}</span>
                <span title={a.triggerObservedAt}>at {formatUtc(a.triggerObservedAt)}</span>
                <span className="status">{a.status === 'CLAIMED' ? `Claimed by ${mine ? 'you' : a.claimedBy}` : 'Open'}</span>
              </div>
              <div className="actions">
                <button onClick={() => onShow(a.assetId)}>Show on map</button>
                {a.status === 'OPEN' && (
                  <button disabled={busy === a.alertId} onClick={() => act(a, () => api.claim(session, a.alertId), 'claimed by you. It is now under "Mine".')}>Claim</button>
                )}
                {a.status === 'CLAIMED' && (mine || supervisor) && (
                  <>
                    <button disabled={busy === a.alertId} onClick={() => act(a, () => api.release(session, a.alertId), 'released.')}>Release</button>
                    <button disabled={busy === a.alertId} onClick={() => { setResolving(a.alertId); setNote(''); }}>Resolve…</button>
                  </>
                )}
              </div>
              {resolving === a.alertId && (
                <form className="resolve" onSubmit={(e) => { e.preventDefault(); void act(a, () => api.resolve(session, a.alertId, note), 'resolved.'); }}>
                  <label htmlFor={`note-${a.alertId}`}>Resolution note (required, up to 500 characters)</label>
                  <textarea id={`note-${a.alertId}`} value={note} maxLength={500} required autoFocus onChange={(e) => setNote(e.target.value)} />
                  <div className="actions">
                    <button type="submit" disabled={!note.trim() || busy === a.alertId}>Resolve alert</button>
                    <button type="button" onClick={() => setResolving(null)}>Cancel</button>
                  </div>
                </form>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}
