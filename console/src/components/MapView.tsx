import { useEffect, useRef } from 'react';
import maplibregl, { type GeoJSONSource, type Map as MlMap } from 'maplibre-gl';
import type { LiveStore } from '../store';
import type { TrackPoint, ZoneFeature } from '../types';
import { displayLon, trackLine, unwrapRing } from '../geo';

interface Props {
  store: LiveStore;
  zones: ZoneFeature[];
  selected: string | null;
  track: TrackPoint[];
  focus: { lat: number; lon: number; seq: number } | null;
  onSelect: (assetId: string) => void;
}

const AREA: [[number, number], [number, number]] = [[166, 29.5], [182.8, 42.5]];
const EMPTY = { type: 'FeatureCollection' as const, features: [] };

/** Arrow and dot icons drawn on a canvas (no image files, no sprite server). SDF so they can be recoloured. */
function addIcons(map: MlMap) {
  const size = 32;
  const draw = (name: string, paint: (c: CanvasRenderingContext2D) => void) => {
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = size;
    const c = canvas.getContext('2d')!;
    c.fillStyle = '#fff';
    paint(c);
    map.addImage(name, c.getImageData(0, 0, size, size), { sdf: true });
  };
  draw('arrow', (c) => { c.beginPath(); c.moveTo(16, 2); c.lineTo(28, 29); c.lineTo(16, 22); c.lineTo(4, 29); c.closePath(); c.fill(); });
  draw('dot', (c) => { c.beginPath(); c.arc(16, 16, 8, 0, Math.PI * 2); c.fill(); });
}

/** A light 1-degree grid instead of a base map (there are no tiles in the air gap). */
function graticule() {
  const features = [];
  for (let lon = 160; lon <= 190; lon++) features.push({ type: 'Feature' as const, properties: {}, geometry: { type: 'LineString' as const, coordinates: [[lon, 25], [lon, 47]] } });
  for (let lat = 25; lat <= 47; lat++) features.push({ type: 'Feature' as const, properties: {}, geometry: { type: 'LineString' as const, coordinates: [[160, lat], [190, lat]] } });
  return { type: 'FeatureCollection' as const, features };
}

/** Top-left corner of the zone's outline (west-most longitude, north-most latitude), in display longitudes. */
function labelPoint(z: ZoneFeature): [number, number] {
  let minLon = Infinity, maxLat = -Infinity;
  for (const poly of z.geometry.coordinates) {
    for (const [x, y] of unwrapRing(poly[0])) {
      if (x < minLon) minLon = x;
      if (y > maxLat) maxLat = y;
    }
  }
  return [minLon, maxLat];
}

export function MapView({ store, zones, selected, track, focus, onSelect }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const mapRef = useRef<MlMap | null>(null);
  const ready = useRef(false);
  const selectRef = useRef(onSelect);
  selectRef.current = onSelect;

  // Create the map once.
  useEffect(() => {
    const map = new maplibregl.Map({
      container: container.current!,
      style: { version: 8, sources: {}, layers: [{ id: 'bg', type: 'background', paint: { 'background-color': '#0d2233' } }] },
      // The monitored area, 166E to 178W (drawn as 166..182 so it is one piece across 180).
      bounds: AREA,
      fitBoundsOptions: { padding: 20 },
      attributionControl: false,
      renderWorldCopies: true,   // needed to show the area east of 180 (drawn as longitudes > 180)
    });
    mapRef.current = map;
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'top-right');
    // Keep the map sized to its box (window resized, side panel changed) and fit the whole area once
    // the layout has its final size; fitting at creation time can use a provisional size.
    const resizer = new ResizeObserver(() => map.resize());
    resizer.observe(container.current!);
    map.on('load', () => {
      map.resize();
      map.fitBounds(AREA, { padding: 20, animate: false });
      addIcons(map);
      map.addSource('grid', { type: 'geojson', data: graticule() });
      map.addLayer({ id: 'grid', type: 'line', source: 'grid', paint: { 'line-color': '#1f3d52', 'line-width': 1 } });
      map.addSource('zones', { type: 'geojson', data: EMPTY });
      map.addLayer({ id: 'zone-fill', type: 'fill', source: 'zones',
        paint: { 'fill-color': ['match', ['get', 'class'], 'RESTRICTED', '#e5484d', '#f5a524'], 'fill-opacity': 0.18 } });
      map.addLayer({ id: 'zone-line-restricted', type: 'line', source: 'zones', filter: ['==', ['get', 'class'], 'RESTRICTED'],
        paint: { 'line-color': '#ff6b6f', 'line-width': 2 } });
      map.addLayer({ id: 'zone-line-advisory', type: 'line', source: 'zones', filter: ['==', ['get', 'class'], 'ADVISORY'],
        paint: { 'line-color': '#f5a524', 'line-width': 1.5, 'line-dasharray': [3, 2] } });
      map.addSource('assets', { type: 'geojson', data: EMPTY });
      map.addLayer({ id: 'selected-ring', type: 'circle', source: 'assets', filter: ['==', ['get', 'selected'], true],
        paint: { 'circle-radius': 14, 'circle-color': 'rgba(0,0,0,0)', 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 2 } });
      map.addLayer({ id: 'assets', type: 'symbol', source: 'assets',
        layout: {
          'icon-image': ['case', ['get', 'hasHeading'], 'arrow', 'dot'],
          'icon-rotate': ['get', 'heading'],
          'icon-rotation-alignment': 'map',
          'icon-size': ['case', ['get', 'alert'], 0.7, 0.45],
          'icon-allow-overlap': true,
          'icon-ignore-placement': true,
        },
        paint: { 'icon-color': ['case', ['get', 'alert'], '#ff4d4f', ['==', ['get', 'kind'], 'AIR'], '#ffffff', '#4cc9f0'] } });
      map.addSource('track', { type: 'geojson', data: EMPTY });
      map.addLayer({ id: 'track', type: 'line', source: 'track', layout: { 'line-join': 'round' },
        paint: { 'line-color': '#9be9a8', 'line-width': 3 } });
      map.on('click', 'assets', (e) => {
        const id = e.features?.[0]?.properties?.assetId;
        if (id) selectRef.current(String(id));
      });
      map.on('mouseenter', 'assets', () => { map.getCanvas().style.cursor = 'pointer'; });
      map.on('mouseleave', 'assets', () => { map.getCanvas().style.cursor = ''; });
      ready.current = true;
    });
    return () => { ready.current = false; resizer.disconnect(); map.remove(); };
  }, []);

  // Zones (static), with a name label per zone. Labels are HTML markers: map text would need glyph
  // files from a font server, and there is none in the air gap.
  useEffect(() => {
    const map = mapRef.current;
    const markers: maplibregl.Marker[] = [];
    const set = () => {
      (map?.getSource('zones') as GeoJSONSource | undefined)?.setData({
        type: 'FeatureCollection',
        features: zones.map((z) => ({ ...z, geometry: { ...z.geometry, coordinates: z.geometry.coordinates.map((poly) => poly.map(unwrapRing)) } })),
      });
      for (const z of zones) {
        const [lon, lat] = labelPoint(z);
        const el = document.createElement('div');
        el.className = `zone-label ${z.properties.class.toLowerCase()}`;
        el.textContent = `${z.properties.zoneId} ${z.properties.name}${z.properties.class === 'ADVISORY' ? ' (advisory)' : ''}`;
        el.setAttribute('aria-hidden', 'true');   // the zone table is the accessible version
        markers.push(new maplibregl.Marker({ element: el, anchor: 'bottom-left' }).setLngLat([lon, lat]).addTo(map!));
      }
    };
    if (ready.current) set(); else map?.once('load', set);
    return () => markers.forEach((m) => m.remove());
  }, [zones]);

  // Assets: redrawn once per second from the store, however many updates arrived meanwhile.
  const selectedRef = useRef(selected);
  selectedRef.current = selected;
  useEffect(() => {
    let lastVersion = -1;
    let lastSelected: string | null = null;
    const timer = window.setInterval(() => {
      const map = mapRef.current;
      if (!map || !ready.current) return;
      if (store.version === lastVersion && selectedRef.current === lastSelected) return;
      lastVersion = store.version;
      lastSelected = selectedRef.current;
      const alerted = new Set<string>();
      store.alerts.forEach((a) => { if (a.status !== 'RESOLVED') alerted.add(a.assetId); });
      const features = [];
      for (const a of store.assets.values()) {
        features.push({
          type: 'Feature' as const,
          geometry: { type: 'Point' as const, coordinates: [displayLon(a.lon), a.lat] },
          properties: {
            assetId: a.assetId, kind: a.kind ?? 'SURFACE', heading: a.headingDeg ?? 0,
            hasHeading: a.headingDeg != null, alert: alerted.has(a.assetId), selected: a.assetId === selectedRef.current,
          },
        });
      }
      (map.getSource('assets') as GeoJSONSource).setData({ type: 'FeatureCollection', features });
    }, 1000);
    return () => window.clearInterval(timer);
  }, [store]);

  // Track of the selected asset.
  useEffect(() => {
    const map = mapRef.current;
    if (!map || !ready.current) return;
    (map.getSource('track') as GeoJSONSource | undefined)?.setData(track.length < 2 ? EMPTY : {
      type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: trackLine(track) },
    });
  }, [track]);

  useEffect(() => {
    if (focus && mapRef.current) mapRef.current.easeTo({ center: [displayLon(focus.lon), focus.lat], zoom: Math.max(mapRef.current.getZoom(), 9.5) });
  }, [focus]);

  return (
    <div className="map" ref={container} role="region"
         aria-label="Map of assets and zones. Use the asset search, the alert list or the zone table to select an asset with the keyboard." />
  );
}
