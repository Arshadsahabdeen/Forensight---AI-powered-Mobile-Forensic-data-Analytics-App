import { useEffect, useMemo, useRef } from 'react';
import L from 'leaflet';
import { feature } from 'topojson-client';
import type { GeometryCollection, Topology } from 'topojson-specification';
import land from 'world-atlas/land-110m.json';
import 'leaflet/dist/leaflet.css';
import 'leaflet.markercluster';
import 'leaflet.markercluster/dist/MarkerCluster.css';
import 'leaflet.markercluster/dist/MarkerCluster.Default.css';
import 'leaflet.heat';
import { formatUtc } from '../../lib/format';
import type { Cluster, CoOccurrence, MovementDevice, Point } from './geospatialApi';

function nearestLongitude(longitude: number, reference: number) {
  return longitude + 360 * Math.round((reference - longitude) / 360);
}

function coords(point: { latitude: number; longitude: number }, reference: number): [number, number] {
  return [point.latitude, nearestLongitude(point.longitude, reference)];
}

function mapLongitude(points: Point[]) {
  if (!points.length) return 0;
  const sorted = points.map((point) => point.longitude).sort((a, b) => a - b);
  let widest = -1;
  let boundary = 0;
  sorted.forEach((value, index) => {
    const next = sorted[index + 1] ?? sorted[0] + 360;
    if (next - value > widest) { widest = next - value; boundary = next; }
  });
  return nearestLongitude(boundary + (360 - widest) / 2, 0);
}
const world = land as unknown as Topology<{ land: GeometryCollection }>;
const landShape = feature(world, world.objects.land);

function pointIcon(color: string, active: boolean) {
  const size = active ? 20 : 14;
  const mark = document.createElement('span');
  mark.style.cssText = 'display:block;width:100%;height:100%;border:2px solid white;border-radius:50%;box-shadow:0 0 0 1px #1e293b;background:' + color;
  return L.divIcon({ html: mark, className: '', iconSize: [size, size] });
}

export function EvidenceMap({ points, movement, clusters, color, mode, trails, showClusters, active, match, fit, focus, onSelect, onCluster }: {
  points: Point[]; movement: MovementDevice[]; clusters: Cluster[]; color: (id: number) => string;
  mode: 'markers' | 'density'; trails: boolean; showClusters: boolean; active?: Point; match?: CoOccurrence;
  fit: number; focus: number; onSelect: (point: Point) => void; onCluster: (cluster: Cluster) => void;
}) {
  const container = useRef<HTMLDivElement>(null);
  const map = useRef<L.Map | null>(null);
  const reference = useMemo(() => mapLongitude(points), [points]);
  const current = useRef({ points, active, match, reference });
  current.current = { points, active, match, reference };
  const hasPoints = points.length > 0;

  useEffect(() => {
    const element = container.current;
    if (!element) return;
    const view = L.map(element, { center: [20, 0], zoom: 2, minZoom: 1, maxZoom: 19, scrollWheelZoom: false });
    map.current = view;
    view.attributionControl.setPrefix('Leaflet');
    view.createPane('offline-basemap').style.zIndex = '180';
    for (const offset of [-360, 0, 360]) L.geoJSON(landShape, {
      pane: 'offline-basemap',
      interactive: false, coordsToLatLng: ([longitude, latitude]) => L.latLng(latitude, longitude + offset),
      style: { color: '#758f89', weight: 1, fillColor: '#c1d0bc', fillOpacity: 1 }
    }).addTo(view);
    view.attributionControl.addAttribution('Natural Earth (offline)');
    const tileUrl = import.meta.env.VITE_MAP_TILE_URL as string | undefined;
    if (tileUrl) {
      const isOpenStreetMap = tileUrl.startsWith('https://tile.openstreetmap.org/');
      const credit = isOpenStreetMap ? document.createElement('a') : document.createElement('span');
      credit.textContent = import.meta.env.VITE_MAP_TILE_ATTRIBUTION || 'Configured tile provider';
      if (credit instanceof HTMLAnchorElement) credit.href = 'https://www.openstreetmap.org/copyright';
      L.tileLayer(tileUrl, {
        attribution: credit.outerHTML,
        maxZoom: 19,
        referrerPolicy: isOpenStreetMap ? 'strict-origin' : 'no-referrer'
      }).addTo(view);
    }
    L.control.scale({ imperial: false }).addTo(view);
    const observer = new ResizeObserver(() => view.invalidateSize({ pan: false }));
    observer.observe(element);
    return () => { observer.disconnect(); view.remove(); map.current = null; };
  }, []);

  useEffect(() => {
    const view = map.current;
    if (!view) return;
    const layer = L.layerGroup().addTo(view);
    if (trails) for (const device of movement) {
      const segments = device.segments;
      let run: [number, number][] = [];
      device.observations.forEach((point, index) => {
        const previous = device.observations[index - 1];
        if (previous && segments[index - 1]?.gap) {
          if (run.length > 1) L.polyline(run, { color: color(device.deviceId), weight: 3, interactive: false }).addTo(layer);
          const from = coords(previous, reference);
          L.polyline([from, coords(point, from[1])], { color: color(device.deviceId), dashArray: '5 8', opacity: 0.55, interactive: false }).addTo(layer);
          run = [];
        }
        run.push(coords(point, run[run.length - 1]?.[1] ?? reference));
      });
      if (run.length > 1) L.polyline(run, { color: color(device.deviceId), weight: 3, interactive: false }).addTo(layer);
    }
    if (showClusters) for (const cluster of clusters) {
      L.circleMarker(coords(cluster, reference), { color: color(cluster.deviceId), radius: Math.min(31, 10 + Math.log2(cluster.observationCount + 1) * 3),
        fillOpacity: 0.18, weight: 2, dashArray: '4 4' })
        .bindTooltip(cluster.observationCount + ' observations').on('click', () => onCluster(cluster)).addTo(layer);
    }
    return () => { view.removeLayer(layer); };
  }, [trails, movement, clusters, color, showClusters, onCluster, reference]);

  useEffect(() => {
    const view = map.current;
    if (!view || points.length === 0) return;
    if (mode === 'density') {
      const heat = L.heatLayer(points.map((point) => L.latLng(coords(point, reference))), { radius: 22, blur: 18, minOpacity: 0.28, maxZoom: 15 }).addTo(view);
      return () => { view.removeLayer(heat); };
    }
    const group = L.markerClusterGroup({ showCoverageOnHover: false, maxClusterRadius: 44, spiderfyOnMaxZoom: true });
    group.addLayers(points.map((point) => {
      const title = (point.deviceName || 'Device ' + point.deviceId) + ', ' + (point.timestamp ? formatUtc(point.timestamp) : 'Undated evidence');
      return L.marker(coords(point, reference), { icon: pointIcon(color(point.deviceId), false), title, alt: title })
        .on('click', () => onSelect(point));
    }));
    view.addLayer(group);
    return () => { view.removeLayer(group); };
  }, [points, color, mode, onSelect, reference]);

  useEffect(() => {
    const view = map.current;
    if (view && hasPoints) view.fitBounds(L.latLngBounds(current.current.points.map((point) => coords(point, current.current.reference))), { maxZoom: 15, padding: [42, 42] });
  }, [hasPoints, fit]);

  useEffect(() => {
    const view = map.current;
    if (!view || focus === 0) return;
    const selection = current.current;
    if (selection.match) {
      const first = coords(selection.match.first, selection.reference);
      view.fitBounds(L.latLngBounds([first, coords(selection.match.second, first[1])]), { maxZoom: 16, padding: [60, 60] });
    } else if (selection.active) view.panInside(coords(selection.active, selection.reference), { padding: [44, 44] });
  }, [focus]);

  useEffect(() => {
    const view = map.current;
    if (!view) return;
    const layer = L.layerGroup().addTo(view);
    if (match) {
      const first = coords(match.first, reference);
      L.polyline([first, coords(match.second, first[1])], { color: '#a21caf', weight: 5, dashArray: '4 6' }).addTo(layer);
      for (const point of [match.first, match.second]) {
        L.marker(coords(point, reference), { icon: pointIcon(color(point.deviceId), true), title: 'Co-occurrence evidence ' + point.evidenceId, zIndexOffset: 300 })
          .on('click', () => onSelect(point)).addTo(layer);
      }
    }
    if (active) L.marker(coords(active, reference), { icon: pointIcon(color(active.deviceId), true), title: 'Selected evidence ' + active.evidenceId, zIndexOffset: 600 })
      .on('click', () => onSelect(active)).addTo(layer);
    if (active?.accuracyMeters != null && active.accuracyMeters > 0) L.circle(coords(active, reference), {
      radius: active.accuracyMeters, color: color(active.deviceId), weight: 1, fillOpacity: 0.08, interactive: false
    }).addTo(layer);
    return () => { view.removeLayer(layer); };
  }, [active, match, color, onSelect, reference]);

  return <div ref={container} className="relative z-0 h-[min(56vh,34rem)] min-h-80 flex-1 bg-[#d7e4e8]" aria-label="Geospatial evidence map" role="region" />;
}
