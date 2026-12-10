import { api, setUnauthorizedHandler } from './api';
import type { LiveStore } from './store';
import type { Alert, Asset, Session } from './types';

export type LinkState =
  | { kind: 'connecting' }
  | { kind: 'live' }
  | { kind: 'interrupted'; since: Date; retryInSec: number };

const SILENCE_LIMIT_MS = 35_000;   // the server sends a heartbeat every 15 s

/**
 * Keeps the console up to date without a page reload:
 *  1. open the event stream (fetch, so the token goes in a header and never in a URL)
 *  2. buffer events while the REST snapshot loads, then apply both (newer wins)
 *  3. if the stream breaks or goes silent: show "interrupted", retry with back-off, and on
 *     success load a fresh snapshot, so nothing missed while disconnected is lost.
 */
export function startLiveLink(session: Session, store: LiveStore, onState: (s: LinkState) => void,
                              onUnauthorized: () => void): () => void {
  let stopped = false;
  let controller: AbortController | null = null;
  let interruptedSince: Date | null = null;
  setUnauthorizedHandler(onUnauthorized);

  async function loadSnapshot() {
    const [assets, alerts] = await Promise.all([api.allAssets(session), api.activeAlerts(session)]);
    store.loadSnapshot(assets.items, alerts);
  }

  async function connectOnce(): Promise<void> {
    controller = new AbortController();
    const ctl = controller;
    let silence = window.setTimeout(() => ctl.abort(), SILENCE_LIMIT_MS);
    const res = await fetch('/api/v1/stream', {
      headers: { Authorization: `Bearer ${session.token}`, Accept: 'text/event-stream' },
      signal: ctl.signal,
    });
    if (res.status === 401) { onUnauthorized(); stopped = true; return; }
    if (!res.ok || !res.body) throw new Error(`stream status ${res.status}`);

    const buffered: Array<[string, unknown]> = [];
    let snapshotLoaded = false;
    const apply = (name: string, data: unknown) => {
      if (name === 'positions') store.applyPositions(data as Asset[]);
      else if (name === 'alerts') store.applyAlerts(data as Alert[]);
      else if (name === 'resync') void loadSnapshot();
    };

    void loadSnapshot().then(() => {
      snapshotLoaded = true;
      for (const [n, d] of buffered) apply(n, d);
      buffered.length = 0;
      interruptedSince = null;
      onState({ kind: 'live' });
    }).catch(() => ctl.abort());

    const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
    let text = '';
    let event = 'message';
    let data = '';
    for (;;) {
      const { value, done } = await reader.read();
      if (done) throw new Error('stream ended');
      window.clearTimeout(silence);
      silence = window.setTimeout(() => ctl.abort(), SILENCE_LIMIT_MS);
      text += value;
      let nl: number;
      while ((nl = text.indexOf('\n')) >= 0) {
        const line = text.slice(0, nl).replace(/\r$/, '');
        text = text.slice(nl + 1);
        if (line === '') {
          if (data) {
            let parsed: unknown;
            try { parsed = JSON.parse(data); } catch { parsed = null; }
            if (snapshotLoaded) apply(event, parsed); else buffered.push([event, parsed]);
          }
          event = 'message';
          data = '';
        } else if (line.startsWith('event:')) {
          event = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          data += line.slice(5).trimStart();
        }
      }
    }
  }

  (async () => {
    let delay = 1;
    while (!stopped) {
      onState(interruptedSince ? { kind: 'interrupted', since: interruptedSince, retryInSec: 0 } : { kind: 'connecting' });
      try {
        await connectOnce();
      } catch {
        /* reconnect below */
      }
      if (stopped) break;
      interruptedSince ??= new Date();
      onState({ kind: 'interrupted', since: interruptedSince, retryInSec: delay });
      await new Promise((r) => setTimeout(r, delay * 1000));
      delay = Math.min(delay * 2, 15);
    }
  })();

  return () => { stopped = true; controller?.abort(); };
}
