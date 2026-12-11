import { useEffect, useRef, useState, type FormEvent } from 'react';
import type { Asset, TrackPoint } from '../types';
import { formatCoord, formatUtc } from '../geo';

export function AssetSearch({ onFind }: { onFind: (id: string) => boolean }) {
  const [value, setValue] = useState('');
  const [error, setError] = useState<string | null>(null);
  function submit(e: FormEvent) {
    e.preventDefault();
    const id = value.trim().toUpperCase();
    setError(onFind(id) ? null : `No asset ${id}.`);
  }
  return (
    <form className="search" onSubmit={submit} role="search">
      <label htmlFor="asset-search">Find asset</label>
      <input id="asset-search" value={value} placeholder="e.g. AST-00042" onChange={(e) => setValue(e.target.value)} />
      <button type="submit">Find</button>
      {error && <span className="error" role="alert">{error}</span>}
    </form>
  );
}

export function AssetPanel({ asset, track, onClose }: { asset: Asset; track: TrackPoint[]; onClose: () => void }) {
  // When another asset is selected (map, alert list, zone table, search), bring its details into
  // view and move keyboard focus there, so keyboard and screen-reader users land on them.
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    heading.current?.closest('.side')?.scrollTo({ top: 0 });   // the details are the first thing in the side panel
    heading.current?.focus({ preventScroll: true });
  }, [asset.assetId]);
  return (
    <section className="panel asset" aria-labelledby="asset-title">
      <div className="panel-head">
        <h2 id="asset-title" ref={heading} tabIndex={-1}>Asset {asset.assetId}</h2>
        <button onClick={onClose} aria-label={`Close details of ${asset.assetId}`}>Close</button>
      </div>
      <dl>
        <dt>Kind</dt><dd>{asset.kind ?? '—'}</dd>
        <dt>Position</dt><dd>{formatCoord(asset.lat, asset.lon)}</dd>
        <dt>Observed</dt><dd title={asset.observedAt}>{formatUtc(asset.observedAt)}</dd>
        <dt>Speed</dt><dd>{asset.speedKn != null ? `${asset.speedKn.toFixed(1)} kn` : '—'}</dd>
        <dt>Heading</dt><dd>{asset.headingDeg != null ? `${(asset.headingDeg % 360).toFixed(0)}°` : '—'}</dd>
        <dt>Source</dt><dd>{asset.source ?? '—'}</dd>
        <dt>Source type</dt><dd>{asset.sourceType ? asset.sourceType.charAt(0) + asset.sourceType.slice(1).toLowerCase() : '—'}</dd>
        <dt>Recent track</dt><dd>{track.length} reports in the last 30 minutes (green line)</dd>
      </dl>
    </section>
  );
}
