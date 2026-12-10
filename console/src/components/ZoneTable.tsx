import { useEffect, useState } from 'react';
import { api } from '../api';
import type { Occupancy, Session } from '../types';

const SHOW = 12;

/** The non-map view: which assets are in which zone right now. Refreshed every 5 seconds. */
export function ZoneTable({ session, onShow }: { session: Session; onShow: (assetId: string) => void }) {
  const [rows, setRows] = useState<Occupancy[] | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let stop = false;
    const load = () => api.occupancy(session).then((r) => { if (!stop) { setRows(r); setFailed(false); } }).catch(() => !stop && setFailed(true));
    load();
    const t = window.setInterval(load, 5000);
    return () => { stop = true; window.clearInterval(t); };
  }, [session]);

  return (
    <section className="panel zones" aria-labelledby="zones-title">
      <h2 id="zones-title">Assets in zones</h2>
      {failed && <p className="error" role="status">Could not refresh; showing the last known list.</p>}
      {!rows ? <p>Loading…</p> : (
        <table>
          <caption className="sr-only">Assets currently inside each zone</caption>
          <thead><tr><th scope="col">Zone</th><th scope="col">Class</th><th scope="col">Assets inside</th></tr></thead>
          <tbody>
            {rows.map((z) => (
              <tr key={z.zoneId}>
                <th scope="row">{z.zoneId} {z.name}</th>
                <td>{z.zoneClass === 'RESTRICTED' ? 'Restricted' : 'Advisory'}</td>
                <td>
                  <span>{z.assetIds.length}{z.truncated ? '+' : ''}</span>{' '}
                  {z.assetIds.slice(0, SHOW).map((id) => (
                    <button key={id} className="link" onClick={() => onShow(id)}>{id}</button>
                  ))}
                  {z.assetIds.length > SHOW && <span> and {z.assetIds.length - SHOW} more</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
