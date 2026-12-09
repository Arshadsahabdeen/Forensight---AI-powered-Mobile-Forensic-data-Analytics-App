import { useCallback, useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery } from '@tanstack/react-query';
import { Download, MapPin, Maximize2, Minimize2, Pause, Play, ScanLine } from 'lucide-react';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader, KeyValueList } from '../../components/ui/Card';
import { Alert, EmptyState } from '../../components/ui/Feedback';
import { Checkbox, Field, Input, SearchInput, Select } from '../../components/ui/Input';
import { Tabs } from '../../components/ui/Tabs';
import { Pagination, Table, Td, Th, Tr } from '../../components/ui/Table';
import { useToast } from '../../components/ui/Toast';
import { useDebounce } from '../../hooks/useDebounce';
import { formatUtc, humanize } from '../../lib/format';
import { friendlyError } from '../../services/errors';
import { EvidenceDrawer } from '../evidence/EvidenceDrawer';
import {
  CountChart, DeviceField, EvidenceLinks, formatDuration, InvestigationPage, NumberField, QueryBody,
  ResetButton, toUtc, UtcField, WorkflowLinks, type Scope
} from '../investigation/common';
import { EvidenceMap } from './EvidenceMap';
import { ModuleSummary, SummarizeButton, type SummaryPoint } from '../investigation/ModuleSummary';
import { geo, type Cluster, type CoOccurrence, type GeoAnalytics, type MovementDevice, type Point } from './geospatialApi';

const PAGE_SIZE = 25;
const PALETTE = ['#2563eb', '#b45309', '#047857', '#7c3aed', '#be185d', '#0e7490', '#b91c1c', '#4d7c0f'];
const DEFAULTS = { deviceId: '', startTime: '', endTime: '', artifactType: '', search: '' };
const distance = (meters: number) => meters >= 1000 ? (meters / 1000).toLocaleString(undefined, { maximumFractionDigits: 2 }) + ' km' : meters.toLocaleString(undefined, { maximumFractionDigits: 1 }) + ' m';
const deviceName = (point: Point) => point.deviceName || 'Device #' + point.deviceId;
const pointLocation = (p: { latitude: number; longitude: number }) => p.latitude.toFixed(6) + ', ' + p.longitude.toFixed(6);
const NO_MOVEMENT: MovementDevice[] = [];
const NO_CLUSTERS: Cluster[] = [];

export default function GeospatialPage() {
  return <InvestigationPage title="Geospatial Investigation" description="Inspect recorded locations, reconstruct movement and compare devices within a case.">
    {(scope) => <GeospatialWorkspace key={scope.caseId + ':' + scope.initialDevice + ':' + scope.initialSearch} {...scope} />}
  </InvestigationPage>;
}

function GeospatialWorkspace({ caseId, devices, initialDevice, initialSearch }: Scope) {
  const [fields, setFields] = useState({ ...DEFAULTS, deviceId: initialDevice, search: initialSearch });
  const [summaryOpen, setSummaryOpen] = useState(false);
  const [showFilters, setShowFilters] = useState(Boolean(initialDevice || initialSearch));
  const [tab, setTab] = useState('records');
  const [page, setPage] = useState(0);
  const [matchPage, setMatchPage] = useState(0);
  const [radius, setRadius] = useState(100);
  const [minimum, setMinimum] = useState(3);
  const [range, setRange] = useState(100);
  const [minutes, setMinutes] = useState(15);
  const [gap, setGap] = useState(60);
  const [mode, setMode] = useState<'markers' | 'density'>('markers');
  const [trails, setTrails] = useState(true);
  const [showClusters, setShowClusters] = useState(true);
  const [expanded, setExpanded] = useState(false);
  const [fit, setFit] = useState(0);
  const [focus, setFocus] = useState(0);
  const [active, setActive] = useState<Point>();
  const [cluster, setCluster] = useState<Cluster>();
  const [match, setMatch] = useState<CoOccurrence>();
  const [evidenceId, setEvidenceId] = useState<number | null>(null);
  const toast = useToast();
  const search = useDebounce(fields.search, 300);
  const filters = useMemo(() => ({ ...fields, search: search.trim(), startTime: toUtc(fields.startTime), endTime: toUtc(fields.endTime) }),
    [fields, search]);
  const validRange = !filters.startTime || !filters.endTime || filters.startTime < filters.endTime;
  const scoped = ['geospatial', caseId, filters];
  const pointQuery = useQuery({ queryKey: [...scoped, 'records', page], enabled: validRange,
    queryFn: ({ signal }) => geo.points(caseId, filters, page, PAGE_SIZE, signal) });
  const mapQuery = useQuery({ queryKey: [...scoped, 'map'], enabled: validRange,
    queryFn: ({ signal }) => geo.points(caseId, filters, 0, 500, signal) });
  const summary = useQuery({ queryKey: [...scoped, 'analytics', radius, minimum, range, minutes, gap], enabled: validRange,
    queryFn: ({ signal }) => geo.analytics(caseId, filters, radius, minimum, range, minutes, gap, signal) });
  const facetOptions = useQuery({ queryKey: ['geospatial', caseId, 'artifact-options'], enabled: Boolean(fields.artifactType),
    queryFn: ({ signal }) => geo.analytics(caseId, {}, 100, 3, 100, 15, 60, signal), staleTime: 60_000 });
  const movement = useQuery({ queryKey: [...scoped, 'movement', gap], enabled: validRange,
    queryFn: ({ signal }) => geo.movement(caseId, filters, gap, signal) });
  const clusters = useQuery({ queryKey: [...scoped, 'clusters', radius, minimum, gap], enabled: validRange && (showClusters || tab === 'clusters'),
    queryFn: ({ signal }) => geo.clusters(caseId, filters, radius, minimum, gap, signal) });
  const matches = useQuery({ queryKey: [...scoped, 'matches', range, minutes, matchPage], enabled: validRange && tab === 'matches',
    queryFn: ({ signal }) => geo.matches(caseId, filters, range, minutes, matchPage, PAGE_SIZE, signal) });
  const exported = useMutation({ mutationFn: () => geo.export(caseId, filters), onError: (error) => toast.error(friendlyError(error)) });

  const points = useMemo(() => {
    const records = new Map<number, Point>();
    for (const device of movement.data?.devices ?? []) for (const point of device.observations) records.set(point.id, point);
    for (const point of mapQuery.data?.items ?? []) records.set(point.id, point);
    return [...records.values()];
  }, [movement.data, mapQuery.data]);
  const mappedDevices = new Set(points.map((point) => point.deviceId));
  const artifactTypes = [...new Set([...(facetOptions.data?.artifactTypes ?? []), ...(summary.data?.artifactTypes ?? []), fields.artifactType].filter(Boolean))];
  const color = useCallback((id: number) => {
    const index = devices.findIndex((device) => device.id === id);
    return PALETTE[(index >= 0 ? index : Math.abs(id)) % PALETTE.length];
  }, [devices]);
  const selectPoint = useCallback((point: Point) => {
    setActive(point);
    setCluster(undefined);
    setMatch(undefined);
    setFocus((n) => n + 1);
  }, []);
  const selectCluster = useCallback((item: Cluster) => {
    setCluster(item);
    setActive(undefined);
    setMatch(undefined);
  }, []);
  const selectMatch = (item: CoOccurrence) => {
    setMatch(item);
    setActive(undefined);
    setCluster(undefined);
    setFocus((n) => n + 1);
  };
  const change = (next: typeof fields) => {
    setSummaryOpen(false);
    setFields(next); setPage(0); setMatchPage(0); setActive(undefined); setMatch(undefined); setCluster(undefined); setFit((n) => n + 1);
  };

  useEffect(() => {
    if (!expanded) return;
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') setExpanded(false); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [expanded]);
  useEffect(() => {
    if (points.length) setFit((n) => n + 1);
  }, [points]);

  return <div className="space-y-4">
    {validRange && <QueryBody query={summary}>{(data) => <LocationSummary data={data} />}</QueryBody>}
    <WorkflowLinks caseId={caseId} deviceId={fields.deviceId} links={[
      { to: '/timeline', label: 'Investigation timeline' }, { to: '/relationships', label: 'Relationship explorer' },
      { to: '/communications', label: 'Communication Intelligence' }, { to: '/evidence', label: 'Evidence search' }
    ]} />
    <Card><CardHeader title="Location evidence scope" actions={<>
      <SummarizeButton disabled={!validRange || fields.search !== search} open={summaryOpen} onClick={() => setSummaryOpen(!summaryOpen)} />
      <Button variant="secondary" aria-expanded={showFilters} aria-controls="location-evidence-filters"
        onClick={() => setShowFilters((value) => !value)}>{showFilters ? 'Hide filters' : 'Show filters'}</Button>
      <ResetButton onClick={() => {
        change(DEFAULTS); setRadius(100); setMinimum(3); setRange(100); setMinutes(15); setGap(60);
        setMode('markers'); setTrails(true); setShowClusters(true);
      }} />
      <Button variant="secondary" icon={<Download className="h-4 w-4" />} disabled={!validRange || !summary.data?.locationCount}
        loading={exported.isPending} onClick={() => exported.mutate()}>Export locations</Button>
    </>} />
      {showFilters && <div id="location-evidence-filters"><CardBody className="grid gap-3 sm:grid-cols-2 xl:grid-cols-5">
        <DeviceField devices={devices} value={fields.deviceId} onChange={(deviceId) => change({ ...fields, deviceId })} />
        <Field label="Artifact type">{(props) => <Select {...props} value={fields.artifactType}
          onChange={(event) => change({ ...fields, artifactType: event.target.value })}>
          <option value="">All artifacts</option>{artifactTypes.map((type) => <option value={type} key={type}>{humanize(type)}</option>)}
        </Select>}</Field>
        <UtcField label="From" value={fields.startTime} onChange={(startTime) => change({ ...fields, startTime })} />
        <UtcField label="To" value={fields.endTime} onChange={(endTime) => change({ ...fields, endTime })} />
        <Field label="Search location evidence">{(props) => <SearchInput {...props} value={fields.search}
          onChange={(event) => change({ ...fields, search: event.target.value })} placeholder="Source or place" />}</Field>
      </CardBody></div>}
      {summaryOpen && validRange && <QueryBody query={summary}>{(data) =>
        <QueryBody query={movement}>{(routes) => <ModuleSummary title="Location findings" onOpenEvidence={setEvidenceId}
          points={locationFindings(data, routes.devices, routes.analysisTruncated)} />}</QueryBody>
      }</QueryBody>}
    </Card>
    {!validRange ? <Alert tone="warning">Choose an end time after the start time.</Alert> : <>
      <div className="grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_19rem]">
        <Card className={expanded ? 'fixed inset-2 z-50 flex flex-col overflow-auto shadow-overlay sm:inset-6' : 'overflow-hidden'}>
          <CardHeader title="Evidence map" description={mode === 'density' ? 'Colors show the relative concentration of plotted observations.' : 'Select a marker to inspect its source record.'}
            actions={<>
              <Button size="sm" variant="secondary" onClick={() => setFit((n) => n + 1)} disabled={!points.length}
                icon={<ScanLine className="h-4 w-4" />}>Fit to evidence</Button>
              <Button size="sm" variant="secondary" onClick={() => setExpanded((value) => !value)}
                icon={expanded ? <Minimize2 className="h-4 w-4" /> : <Maximize2 className="h-4 w-4" />}>{expanded ? 'Exit fullscreen' : 'Fullscreen'}</Button>
            </>} />
          <div className="flex flex-wrap items-center gap-x-4 gap-y-2 border-b border-slate-200 px-4 py-2">
            <label className="flex items-center gap-2 text-sm">Display
              <Select className="w-auto" value={mode} onChange={(event) => setMode(event.target.value === 'density' ? 'density' : 'markers')}>
                <option value="markers">Clustered markers</option><option value="density">Density heatmap</option>
              </Select>
            </label>
            <Checkbox label="Movement trails" checked={trails} onChange={(event) => setTrails(event.target.checked)} />
            <Checkbox label="Activity zones" checked={showClusters} onChange={(event) => setShowClusters(event.target.checked)} />
          </div>
          <QueryBody query={mapQuery}>{() => <>
            <EvidenceMap points={points} movement={movement.data?.devices ?? NO_MOVEMENT} clusters={clusters.data?.items ?? NO_CLUSTERS}
              color={color} mode={mode} trails={trails} showClusters={showClusters} active={active} match={match} fit={fit} focus={focus}
              onSelect={selectPoint} onCluster={selectCluster} />
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2 border-t border-slate-200 px-4 py-3 text-xs text-slate-600" aria-label="Map legend">
              {devices.filter((device) => mappedDevices.has(device.id)).map((device) => (
                <span key={device.id} className="flex items-center gap-1.5"><span className="h-3 w-3 rounded-full" style={{ backgroundColor: color(device.id) }} aria-hidden />{device.deviceName}</span>
              ))}
              {trails && <span>Lines connect recorded points. Dashes indicate an observation gap.</span>}
              {showClusters && <span>Dashed rings mark activity zones.</span>}
              {match && <span className="text-fuchsia-700">Magenta marks a potential co-occurrence.</span>}
              {!points.length && <span>No location markers match this scope.</span>}
              {summary.data && points.length < summary.data.locationCount && <span>{points.length.toLocaleString()} locations plotted. The evidence table includes every matching record.</span>}
            </div>
          </>}</QueryBody>
          {expanded && (active || cluster || match) && <CardBody className="shrink-0 border-t border-slate-200">
            {active && <PointDetails point={active} onOpen={setEvidenceId} />}
            {cluster && <ClusterDetails cluster={cluster} onOpen={setEvidenceId} />}
            {match && <div className="grid gap-4 sm:grid-cols-2"><PointDetails point={match.first} onOpen={setEvidenceId} /><PointDetails point={match.second} onOpen={setEvidenceId} /></div>}
          </CardBody>}
        </Card>
        <Card>
          <CardHeader title={match ? 'Potential co-occurrence' : cluster ? 'Activity zone' : active ? 'Location record' : 'Selected evidence'} />
          <CardBody>
            {active ? <PointDetails point={active} onOpen={setEvidenceId} /> : cluster ? <ClusterDetails cluster={cluster} onOpen={setEvidenceId} /> : match ? <>
              <p className="mb-3 text-sm">{match.explanation}</p>
              <div className="space-y-3"><PointDetails point={match.first} onOpen={setEvidenceId} /><PointDetails point={match.second} onOpen={setEvidenceId} /></div>
            </> : <p className="text-sm text-slate-600">Select a marker, a location record, an activity zone or a co-occurrence to see its evidence.</p>}
          </CardBody>
        </Card>
      </div>
      <Card>
        <Tabs label="Geospatial analysis" active={tab} onChange={setTab} tabs={[
          { id: 'records', label: 'Location records' }, { id: 'movement', label: 'Movement timeline' },
          { id: 'clusters', label: 'Frequently visited locations' }, { id: 'matches', label: 'Co-occurrences' },
          { id: 'activity', label: 'Location activity' }
        ]} />
        <div role="tabpanel" id={'panel-' + tab} aria-labelledby={'tab-' + tab}>
          {tab === 'records' && <QueryBody query={pointQuery}>{(data) => data.items.length ? <>
            <Table label="Location observations" minWidth={740}><thead><tr><Th>Recorded time</Th><Th>Device</Th><Th>Location</Th><Th>Source</Th><Th>Evidence</Th></tr></thead>
              <tbody>{data.items.map((point) => <Tr key={point.id} selected={active?.id === point.id}>
                <Td>{formatUtc(point.timestamp)}</Td><Td>{deviceName(point)}</Td>
                <Td><button type="button" className="link text-left" onClick={() => selectPoint(point)}>{point.location || point.title || pointLocation(point)}</button></Td>
                <Td>{humanize(point.source)}<br /><span className="text-xs text-slate-500">{humanize(point.artifactType)}</span></Td>
                <Td><EvidenceLinks ids={[point.evidenceId]} onOpen={setEvidenceId} /></Td>
              </Tr>)}</tbody></Table>
            <Pagination {...data} onPage={setPage} />
          </> : <EmptyState icon={<MapPin className="h-6 w-6" />} title="No location evidence found"
            description="Import evidence with recorded coordinates or broaden the active filters." />}</QueryBody>}
          {tab === 'movement' && <CardBody className="space-y-4">
            <div className="max-w-xs"><NumberField label="Flag gaps longer than (minutes)" value={gap} min={1} max={10080} onChange={setGap} /></div>
            <QueryBody query={movement}>{(data) => data.devices.length ? <MovementPlayback key={JSON.stringify(filters) + ':' + gap}
              devices={data.devices} onSelect={selectPoint} onOpen={setEvidenceId} /> :
              <EmptyState title="No dated locations" description="Movement reconstruction requires a recorded timestamp." />}</QueryBody>
          </CardBody>}
          {tab === 'clusters' && <CardBody className="space-y-4">
            <div className="grid max-w-2xl gap-3 sm:grid-cols-2">
              <NumberField label="Clustering radius (meters)" value={radius} min={1} max={50000} onChange={setRadius} />
              <NumberField label="Minimum observations" value={minimum} min={1} max={500} onChange={setMinimum} />
            </div>
            <QueryBody query={clusters}>{(data) => data.items.length ? <Table label="Activity zones" minWidth={650}><thead><tr><Th>Center</Th><Th>Device</Th><Th>Observations</Th><Th>Visits</Th><Th>Observed dwell</Th><Th>Details</Th></tr></thead>
              <tbody>{data.items.map((item) => <Tr key={item.id}><Td>{pointLocation(item)}</Td><Td>{item.deviceName}</Td><Td>{item.observationCount}</Td>
                <Td>{item.visitCount}</Td><Td>{formatDuration(item.observedDwellSeconds)}</Td>
                <Td><button type="button" className="link" onClick={() => selectCluster(item)}>Inspect zone</button></Td>
              </Tr>)}</tbody></Table> : <EmptyState title="No qualifying activity zones" description="Adjust clustering radius or minimum observations for this evidence scope." />}</QueryBody>
          </CardBody>}
          {tab === 'matches' && <CardBody className="space-y-4">
            <Alert>Potential co-occurrences are investigative leads based on the recorded distance and time thresholds.</Alert>
            <div className="grid max-w-2xl gap-3 sm:grid-cols-2">
              <NumberField label="Maximum distance (meters)" value={range} min={1} max={50000} onChange={(value) => { setRange(value); setMatchPage(0); setMatch(undefined); }} />
              <NumberField label="Maximum time difference (minutes)" value={minutes} min={1} max={1440} onChange={(value) => { setMinutes(value); setMatchPage(0); setMatch(undefined); }} />
            </div>
            <QueryBody query={matches}>{(data) => data.items.length ? <>
              <Table label="Potential co-occurrences" minWidth={740}><thead><tr><Th>First device and observation</Th><Th>Second device and observation</Th><Th>Distance</Th><Th>Time difference</Th><Th>Map</Th></tr></thead>
                <tbody>{data.items.map((item) => <Tr key={item.first.id + ':' + item.second.id}>
                  {[item.first, item.second].map((point) => <Td key={point.id}><strong>{deviceName(point)}</strong><br />{formatUtc(point.timestamp)}<br />
                    <span className="text-xs">{pointLocation(point)} {point.accuracyMeters != null && '±' + distance(point.accuracyMeters)}</span>
                    <EvidenceLinks ids={[point.evidenceId]} onOpen={setEvidenceId} /></Td>)}
                  <Td>{distance(item.distanceMeters)}</Td><Td>{formatDuration(item.timeDifferenceSeconds)}</Td>
                  <Td><button type="button" className="link" onClick={() => selectMatch(item)}>Show match</button></Td>
                </Tr>)}</tbody></Table>
              <Pagination {...data} onPage={setMatchPage} />
            </> : <EmptyState title="No potential co-occurrences" description="Check that at least two devices have dated location records within the selected thresholds." />}</QueryBody>
          </CardBody>}
          {tab === 'activity' && <QueryBody query={summary}>{(data) => <CardBody className="grid gap-4 lg:grid-cols-2">
            <CountChart title="Locations by date (UTC)" entries={Object.entries(data.byDay).map(([label, count]) => ({ label, count }))}
              onSelect={(day) => {
                const next = new Date(day + 'T00:00:00Z');
                if (!Number.isFinite(next.getTime())) return;
                next.setUTCDate(next.getUTCDate() + 1);
                change({ ...fields, startTime: day + 'T00:00', endTime: next.toISOString().slice(0, 16) });
              }} />
            <CountChart title="Locations by source" entries={Object.entries(data.bySource).map(([label, count]) => ({ label: humanize(label), count }))} />
          </CardBody>}</QueryBody>}
        </div>
      </Card>
    </>}
    <EvidenceDrawer evidenceId={evidenceId} onClose={() => setEvidenceId(null)} onSelect={setEvidenceId} />
  </div>;
}

function locationFindings(data: GeoAnalytics, routes: MovementDevice[], truncated: boolean): SummaryPoint[] {
  if (!data.locationCount) return [{ text: 'No location records match these filters.' }];
  const place = (point: Point) => point.location || pointLocation(point);
  const points: SummaryPoint[] = [{
    text: `${data.locationCount.toLocaleString()} location records across ${data.deviceCount} ${data.deviceCount === 1 ? 'device' : 'devices'}.`
  }];
  const sorted = [...routes].sort((a, b) => b.observations.length - a.observations.length);
  for (const { first, last, deviceName, segments, observations } of sorted.slice(0, 3)) {
    const gap = segments.some((segment) => segment.gap);
    const stop = observations.find((point) => point.id !== first.id && point.id !== last.id
      && point.location && point.location !== first.location && point.location !== last.location);
    points.push({
      text: <><strong>{deviceName}</strong> was recorded at {place(first)} on {formatUtc(first.timestamp)}
        {stop && <>, then at {place(stop)} on {formatUtc(stop.timestamp)}</>}
        {first.id !== last.id && <> and later at {place(last)} on {formatUtc(last.timestamp)}</>}.
        {gap && ' There is a gap in the records between observations.'}</>,
      evidenceIds: stop ? [first.evidenceId, stop.evidenceId, last.evidenceId] : [first.evidenceId, last.evidenceId]
    });
  }
  if (!routes.length) points.push({ text: 'There are no time-stamped observations to reconstruct movement.' });
  if (data.coOccurrenceCount) points.push({ text: `${data.coOccurrenceCount.toLocaleString()} pairs of device observations were close in time and location under the current thresholds.` });
  if (truncated || data.analysisTruncated || sorted.length > 3) points.push({ text: 'This gist shows part of the available location analysis. See the movement timeline for more detail.' });
  points.push({ text: 'These records place devices. Establishing who carried them and which route they took requires supporting evidence.' });
  return points;
}

function LocationSummary({ data }: { data: GeoAnalytics }) {
  const days = Object.keys(data.byDay).sort();
  const date = (day: string) => new Intl.DateTimeFormat('en-GB', {
    timeZone: 'UTC', day: 'numeric', month: 'short', year: 'numeric'
  }).format(new Date(day + 'T00:00:00Z'));
  const coverage = days.length > 1 ? `${date(days[0])} to ${date(days[days.length - 1])} (UTC)`
    : days.length === 1 ? `${date(days[0])} (UTC)` : 'No dated location observations in this scope.';
  const metrics = [
    ['Location records', data.locationCount.toLocaleString()], ['Devices with locations', data.deviceCount.toLocaleString()],
    ['Activity zones', data.clusterCount.toLocaleString()], ['Observed displacement', distance(data.totalDistanceMeters)],
    ['Potential co-occurrences', data.coOccurrenceCount.toLocaleString()]
  ];
  return (
    <Card>
      <CardHeader title="Location summary" description={coverage} />
      <CardBody className="space-y-3">
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-5">
          {metrics.map(([label, value]) => <div key={label}>
            <dt className="text-xs text-slate-600">{label}</dt>
            <dd className="mt-1 text-lg font-semibold tabular-nums text-slate-950">{value}</dd>
          </div>)}
        </dl>
        <p className="text-xs text-slate-600">Co-occurrences indicate recorded device proximity. Confirm who was present using other evidence.</p>
        {data.analysisTruncated && <Alert tone="warning">The analysis reached a processing limit. Narrow the evidence scope for complete movement, clustering and co-occurrence results.</Alert>}
      </CardBody>
    </Card>
  );
}

function PointDetails({ point, onOpen }: { point: Point; onOpen: (id: number) => void }) {
  return <>
    <KeyValueList columns={1} items={[
      { label: 'Device', value: deviceName(point) }, { label: 'Recorded time', value: formatUtc(point.timestamp) },
      { label: 'Coordinates', value: pointLocation(point) }, { label: 'Source', value: humanize(point.source) },
      { label: 'Accuracy', value: point.accuracyMeters == null ? 'Unavailable' : '±' + distance(point.accuracyMeters) },
      { label: 'Artifact', value: humanize(point.artifactType) }, { label: 'Original reference', value: point.sourceRecordRef },
      { label: 'Original timestamp', value: point.originalTimestamp }
    ]} />
    <EvidenceLinks ids={[point.evidenceId]} onOpen={onOpen} />
  </>;
}

function ClusterDetails({ cluster, onOpen }: { cluster: Cluster; onOpen: (id: number) => void }) {
  return <>
    <KeyValueList columns={1} items={[
      { label: 'Device', value: cluster.deviceName }, { label: 'Approximate center', value: pointLocation(cluster) },
      { label: 'Observations', value: cluster.observationCount }, { label: 'Visits', value: cluster.visitCount },
      { label: 'Approximate observed dwell', value: formatDuration(cluster.observedDwellSeconds) },
      { label: 'First observation', value: formatUtc(cluster.firstTimestamp) }, { label: 'Last observation', value: formatUtc(cluster.lastTimestamp) }
    ]} />
    <EvidenceLinks ids={cluster.evidenceIds} onOpen={onOpen} />
    {cluster.visits?.length > 0 && <details className="mt-3 text-sm"><summary className="link cursor-pointer">Recorded visit intervals</summary>
      <ol className="record-scroll mt-2 space-y-2" tabIndex={0} aria-label="Location visits">{cluster.visits.map((visit, index) => <li key={index} className="border-t border-slate-200 pt-2 text-xs">
        {formatUtc(visit.firstTimestamp)} to {formatUtc(visit.lastTimestamp)} · {formatDuration(visit.observedDwellSeconds)}
        <EvidenceLinks ids={[visit.firstEvidenceId, visit.lastEvidenceId]} onOpen={onOpen} />
      </li>)}</ol></details>}
  </>;
}

function MovementPlayback({ devices, onSelect, onOpen }: { devices: MovementDevice[]; onSelect: (point: Point) => void; onOpen: (id: number) => void }) {
  const [deviceId, setDeviceId] = useState(devices[0].deviceId);
  const [index, setIndex] = useState(0);
  const [running, setRunning] = useState(false);
  const [speed, setSpeed] = useState(1);
  const device = devices.find((item) => item.deviceId === deviceId) ?? devices[0];
  const observations = device.observations;
  const active = observations[index];
  const segment = device.segments[index - 1];

  useEffect(() => {
    if (!running) return;
    if (index >= observations.length - 1) { setRunning(false); return; }
    const timer = setTimeout(() => {
      const next = index + 1;
      setIndex(next);
      onSelect(observations[next]);
    }, 1000 / speed);
    return () => clearTimeout(timer);
  }, [running, observations, index, speed, onSelect]);

  function seek(next: number) { setIndex(next); if (observations[next]) onSelect(observations[next]); }

  return <div className="space-y-4">
    <Alert>Playback advances through timestamped observations. The trails and distances use straight lines between recorded coordinates.</Alert>
    <div className="grid gap-3 sm:grid-cols-3">
      <Field label="Playback device">{(props) => <Select {...props} value={device.deviceId} onChange={(event) => {
        const id = Number(event.target.value);
        setRunning(false); setIndex(0); setDeviceId(id);
        const first = devices.find((item) => item.deviceId === id)?.first;
        if (first) onSelect(first);
      }}>{devices.map((item) => <option key={item.deviceId} value={item.deviceId}>{item.deviceName}</option>)}</Select>}</Field>
      <Field label="Playback speed">{(props) => <Select {...props} value={speed} onChange={(event) => setSpeed(Number(event.target.value))}>
        {[0.5, 1, 2, 4].map((value) => <option key={value} value={value}>{value}×</option>)}
      </Select>}</Field>
      <div className="flex items-end">
        <Button variant="secondary" disabled={observations.length < 2} icon={running ? <Pause className="h-4 w-4" /> : <Play className="h-4 w-4" />} onClick={() => {
          if (!running) seek(index >= observations.length - 1 ? 0 : index);
          setRunning(!running);
        }}>{running ? 'Pause' : 'Play'}</Button>
      </div>
    </div>
    <Field label={'Select timestamp · ' + formatUtc(active?.timestamp)}>{(props) => <Input {...props} type="range" min={0}
      max={Math.max(0, observations.length - 1)} value={index} aria-valuetext={formatUtc(active?.timestamp)}
      onChange={(event) => { setRunning(false); seek(Number(event.target.value)); }} />}</Field>
    <KeyValueList columns={3} items={[
      { label: 'Observation', value: active ? (index + 1) + ' of ' + observations.length : '—' },
      { label: 'First recorded location', value: device.first && <button type="button" className="link text-left" onClick={() => { setRunning(false); seek(0); }}>{formatUtc(device.first.timestamp)} · {pointLocation(device.first)}</button> },
      { label: 'Last recorded location', value: device.last && <button type="button" className="link text-left" onClick={() => { setRunning(false); seek(observations.length - 1); }}>{formatUtc(device.last.timestamp)} · {pointLocation(device.last)}</button> },
      { label: 'Total observed displacement', value: distance(device.totalDistanceMeters) },
      { label: 'From previous observation', value: segment ? distance(segment.distanceMeters) + ' over ' + formatDuration(segment.elapsedSeconds) : '—' },
      { label: 'Large observation gaps', value: device.segments.filter((item) => item.gap).length }
    ]} />
    {segment?.gap && <Alert tone="warning">This segment crosses a large observation gap.</Alert>}
    {active && <EvidenceLinks ids={[active.evidenceId]} onOpen={onOpen} />}
  </div>;
}
