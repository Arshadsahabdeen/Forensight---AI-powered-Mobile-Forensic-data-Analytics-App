import { useMemo, useRef, useState } from 'react';
import { useMutation, useQuery } from '@tanstack/react-query';
import { Download, MessagesSquare } from 'lucide-react';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader, Stat } from '../../components/ui/Card';
import { Alert, EmptyState } from '../../components/ui/Feedback';
import { Field, Input, SearchInput, Select } from '../../components/ui/Input';
import { Tabs } from '../../components/ui/Tabs';
import { Pagination, Table, Td, Th, Tr } from '../../components/ui/Table';
import { useToast } from '../../components/ui/Toast';
import { useDebounce } from '../../hooks/useDebounce';
import { formatUtc, humanize } from '../../lib/format';
import { friendlyError } from '../../services/errors';
import { EvidenceDrawer } from '../evidence/EvidenceDrawer';
import {
  CountChart, DeviceField, EvidenceLinks, formatDuration, InvestigationPage, QueryBody, ResetButton, toUtc, UtcField, WorkflowLinks, type Scope
} from '../investigation/common';
import { communications, type Cell, type Filters, type Graph, type Stats } from './communicationsApi';
import { ModuleSummary, SummarizeButton, type SummaryPoint } from '../investigation/ModuleSummary';
import { CommunicationGraph } from './CommunicationGraph';
import { Anomalies, BehavioralPatterns, IncidentComparison } from './CommunicationFindings';

const PAGE_SIZE = 25;
const TYPES = ['CALL', 'SMS', 'WHATSAPP', 'TELEGRAM', 'EMAIL', 'MESSAGE'];
const DIRECTIONS = ['INCOMING', 'OUTGOING', 'MISSED', 'UNKNOWN'];
const DAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
const DEFAULTS = { deviceId: '', from: '', to: '', contact: '', direction: '', application: '', type: '', search: '' };
type Fields = typeof DEFAULTS;
type TimeBucket = Pick<Cell, 'dayOfWeek' | 'hour'>;

export default function CommunicationsPage() {
  return <InvestigationPage title="Communication Intelligence" description="Trace communication activity, observed relationships and changes around an incident.">
    {(scope) => <CommunicationWorkspace key={scope.caseId + ':' + scope.initialDevice + ':' + scope.incident + ':' + scope.initialSearch} {...scope} />}
  </InvestigationPage>;
}

function CommunicationWorkspace({ caseId, devices, initialDevice, canEdit, incident, initialSearch }: Scope) {
  const [fields, setFields] = useState({ ...DEFAULTS, deviceId: initialDevice, search: initialSearch });
  const [summaryOpen, setSummaryOpen] = useState(false);
  const [tab, setTab] = useState(incident ? 'incident' : 'activity');
  const [cell, setCell] = useState<TimeBucket>();
  const [page, setPage] = useState(0);
  const [evidenceId, setEvidenceId] = useState<number | null>(null);
  const recordsHeading = useRef<HTMLSpanElement>(null);
  const toast = useToast();
  const contact = useDebounce(fields.contact.trim(), 300);
  const search = useDebounce(fields.search.trim(), 300);
  const filters: Filters = useMemo(() => ({ ...fields, contact, search, from: toUtc(fields.from), to: toUtc(fields.to) }), [fields, contact, search]);
  const validRange = !filters.from || !filters.to || filters.from < filters.to;
  const key = ['communications', caseId, filters];
  const stats = useQuery({ queryKey: [...key, 'stats'], enabled: validRange,
    queryFn: ({ signal }) => communications.stats(caseId, filters, signal) });
  const applications = useQuery({ queryKey: ['communications', caseId, 'applications'],
    queryFn: ({ signal }) => communications.stats(caseId, {}, signal), staleTime: 60_000, enabled: Boolean(fields.application) });
  const heatmap = useQuery({ queryKey: [...key, 'heatmap'], enabled: validRange && tab === 'activity',
    queryFn: ({ signal }) => communications.heatmap(caseId, filters, signal) });
  const records = useQuery({ queryKey: [...key, 'records', page, cell], enabled: validRange && tab === 'activity',
    queryFn: ({ signal }) => communications.records(caseId, filters, page, PAGE_SIZE, cell, signal) });
  const graph = useQuery({ queryKey: [...key, 'graph'], enabled: summaryOpen && validRange && Boolean(stats.data?.total),
    queryFn: ({ signal }) => communications.graph(caseId, filters, signal) });
  const exported = useMutation({ mutationFn: () => communications.export(caseId, filters, cell),
    onError: (error) => toast.error(friendlyError(error)) });
  const options = [...new Set([...(applications.data?.applications ?? stats.data?.applications ?? []).map(({ label }) => label), fields.application].filter(Boolean))];
  const deviceLabel = (id: number) => devices.find((d) => d.id === id)?.deviceName ?? 'Device #' + id;

  function change(next: Fields) { setSummaryOpen(false); setFields(next); setPage(0); setCell(undefined); }

  function selectBucket(bucket: TimeBucket) {
    setCell(bucket);
    setPage(0);
    recordsHeading.current?.focus();
  }

  return <div className="space-y-4">
    <WorkflowLinks caseId={caseId} deviceId={fields.deviceId} links={[
      { to: '/timeline', label: 'Investigation timeline' }, { to: '/relationships', label: 'Relationship explorer' },
      { to: '/geospatial', label: 'Geospatial Investigation' }, { to: '/evidence', label: 'Evidence search' }
    ]} />
    <Card><CardHeader title="Communication evidence scope" actions={<>
      <SummarizeButton disabled={!validRange || fields.search.trim() !== search || fields.contact.trim() !== contact} open={summaryOpen} onClick={() => setSummaryOpen(!summaryOpen)} />
      <ResetButton onClick={() => change(DEFAULTS)} />
      <Button variant="secondary" disabled={!validRange || !stats.data?.total} loading={exported.isPending}
        onClick={() => exported.mutate()} icon={<Download className="h-4 w-4" />}>Export communications</Button>
    </>} />
      <CardBody className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <DeviceField devices={devices} value={fields.deviceId} onChange={(deviceId) => change({ ...fields, deviceId })} />
        <UtcField label="From" value={fields.from} onChange={(from) => change({ ...fields, from })} />
        <UtcField label="To" value={fields.to} onChange={(to) => change({ ...fields, to })} />
        <Field label="Contact identifier">{(props) => <Input {...props} value={fields.contact} placeholder="Phone or account"
          onChange={(event) => change({ ...fields, contact: event.target.value })} />}</Field>
        <Field label="Direction">{(props) => <Select {...props} value={fields.direction} onChange={(event) => change({ ...fields, direction: event.target.value })}>
          <option value="">All directions</option>{DIRECTIONS.map((item) => <option key={item} value={item}>{humanize(item)}</option>)}
        </Select>}</Field>
        <Field label="Application">{(props) => <Select {...props} value={fields.application} onChange={(event) => change({ ...fields, application: event.target.value })}>
          <option value="">All applications</option>{options.map((item) => <option key={item} value={item}>{item}</option>)}
        </Select>}</Field>
        <Field label="Communication type">{(props) => <Select {...props} value={fields.type} onChange={(event) => change({ ...fields, type: event.target.value })}>
          <option value="">All types</option>{TYPES.map((item) => <option key={item} value={item}>{humanize(item)}</option>)}
        </Select>}</Field>
        <Field label="Search communications">{(props) => <SearchInput {...props} value={fields.search}
          onChange={(event) => change({ ...fields, search: event.target.value })} placeholder="Participants or content" />}</Field>
      </CardBody>
      {summaryOpen && validRange && <QueryBody query={stats}>{(data) =>
        <ModuleSummary title="Communication findings" onOpenEvidence={setEvidenceId}
          points={communicationFindings(data, graph.data)}>
          {cell && <p className="text-xs text-slate-600">This summary covers the active filters across all heatmap hours.</p>}
          {data.total > 0 && graph.isPending && <p className="text-xs text-slate-600" role="status">Checking who was in contact…</p>}
          {graph.isError && <p className="text-xs text-slate-600" role="status">Participant pairs are unavailable. <button type="button" className="link" onClick={() => void graph.refetch()}>Retry</button></p>}
        </ModuleSummary>
      }</QueryBody>}
    </Card>
    {!validRange ? <Alert tone="warning">Choose an end time after the start time.</Alert> : <>
      <QueryBody query={stats}>{(data) => <Summary stats={data} />}</QueryBody>
      <Tabs label="Communication analysis" active={tab} onChange={setTab} tabs={[
        { id: 'activity', label: 'Activity & records' }, { id: 'network', label: 'Relationship network' },
        { id: 'patterns', label: 'Behavioral patterns' }, { id: 'anomalies', label: 'Anomaly review' }, { id: 'incident', label: 'Incident comparison' }
      ]} />
      <div role="tabpanel" id={'panel-' + tab} aria-labelledby={'tab-' + tab} className="space-y-4">
        {tab === 'activity' && <>
          <Card><CardHeader title="Communication activity heatmap" description="Select a day and hour to see the underlying records. Hours use UTC." />
            <QueryBody query={heatmap}>{(data) => <Heatmap data={data} selected={cell} onSelect={selectBucket} />}</QueryBody>
          </Card>
          <Card>
            <CardHeader title={<span ref={recordsHeading} tabIndex={-1} className="outline-none">{fields.contact.trim() ? 'Contact history' : 'Communication records'}</span>}
              description={cell ? DAYS[cell.dayOfWeek - 1] + ', ' + hourLabel(cell.hour) + ' UTC' : undefined}
              actions={cell && <Button size="sm" variant="secondary" onClick={() => { setCell(undefined); setPage(0); }}>Clear heatmap selection</Button>} />
            <QueryBody query={records}>{(data) => data.content.length ? <>
              <Table label="Communication records" minWidth={800}><thead><tr><Th>Timestamp</Th><Th>Device</Th><Th>Participants</Th><Th>Type and direction</Th><Th>Duration</Th><Th>Original evidence</Th></tr></thead>
                <tbody>{data.content.map((row) => <Tr key={row.id}>
                  <Td>{formatUtc(row.timestamp)}</Td><Td>{row.deviceName || deviceLabel(row.deviceId)}</Td>
                  <Td><div className="max-w-[18rem] break-words">{row.contact
                    ? <button type="button" className="link break-all text-left" onClick={() => change({ ...fields, contact: row.contact! })}>{row.contact}</button>
                    : 'Unknown contact'}</div>
                    {(row.sender || row.receiver) && <div className="mt-1 max-w-[18rem] break-all text-xs text-slate-500">{row.sender || 'Unknown sender'} → {row.receiver || 'Unknown receiver'}</div>}
                  </Td>
                  <Td>{humanize(row.type)} · {humanize(row.direction)}<br /><span className="text-xs text-slate-500">{row.application}</span></Td>
                  <Td>{formatDuration(row.durationSeconds)}</Td>
                  <Td><EvidenceLinks ids={[row.evidenceId]} onOpen={setEvidenceId} /></Td>
                </Tr>)}</tbody></Table>
              <Pagination {...data} onPage={setPage} />
            </> : <EmptyState icon={<MessagesSquare className="h-6 w-6" />} title="No communication records found"
              description="Import communication evidence or broaden the active filters." />}</QueryBody>
          </Card>
          <QueryBody query={stats}>{(data) => <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">
            <CountChart title="Most contacted" entries={data.contacts.map(({ contact, count }) => ({ label: contact, count }))}
              selected={fields.contact} onSelect={(contact) => change({ ...fields, contact: contact === fields.contact ? '' : contact })} />
            <CountChart title="Applications" entries={data.applications} selected={fields.application}
              onSelect={(application) => change({ ...fields, application: application === fields.application ? '' : application })} />
            <CountChart title="Direction" entries={data.directions} selected={fields.direction}
              onSelect={(direction) => change({ ...fields, direction: direction === fields.direction ? '' : direction })} />
            <CountChart title="Daily frequency (UTC)" entries={data.daily} onSelect={(day) => {
              const next = new Date(day + 'T00:00:00Z');
              if (!Number.isFinite(next.getTime())) return;
              next.setUTCDate(next.getUTCDate() + 1);
              change({ ...fields, from: day + 'T00:00', to: next.toISOString().slice(0, 16) });
            }} />
            <CountChart title="Hourly totals (UTC)" entries={data.hourly.map((item) => ({ ...item, label: hourLabel(Number(item.label)) }))} />
            <CountChart title="Weekday totals (UTC)" entries={data.weekdays.map((item) => ({ ...item, label: DAYS[Number(item.label) - 1] ?? item.label }))} />
          </div>}</QueryBody>
        </>}
        {tab === 'network' && <CommunicationGraph caseId={caseId} filters={filters} deviceLabel={deviceLabel} onOpen={setEvidenceId} />}
        {tab === 'patterns' && <BehavioralPatterns caseId={caseId} filters={filters} deviceLabel={deviceLabel} onOpen={setEvidenceId} />}
        {tab === 'anomalies' && <Anomalies key={JSON.stringify(filters)} caseId={caseId} filters={filters} canEdit={canEdit} deviceLabel={deviceLabel} onOpen={setEvidenceId} />}
        {tab === 'incident' && <IncidentComparison caseId={caseId} filters={filters} initialIncident={incident} deviceLabel={deviceLabel} onOpen={setEvidenceId} />}
      </div>
    </>}
    <EvidenceDrawer evidenceId={evidenceId} onClose={() => setEvidenceId(null)} onSelect={setEvidenceId} />
  </div>;
}

function communicationFindings(stats: Stats, graph?: Graph): SummaryPoint[] {
  if (!stats.total) return [{ text: 'No communications match these filters.' }];
  const points: SummaryPoint[] = [{
    text: `${stats.total.toLocaleString()} communication records match the filters. ${stats.incoming} incoming, ${stats.outgoing} outgoing, and ${stats.missed} missed.`
  }];
  const labels = new Map(graph?.nodes.map((node) => [node.id, node.label]));
  const pairs = (graph?.edges ?? []).filter((edge) => edge.type === 'COMMUNICATION_RECORD')
    .sort((a, b) => b.weight - a.weight).slice(0, 3);
  for (const pair of pairs) {
    points.push({
      text: <><strong>{labels.get(pair.source) ?? pair.source}</strong> and <strong>{labels.get(pair.target) ?? pair.target}</strong>
        {' '}appear together in {pair.weight.toLocaleString()} communication {pair.weight === 1 ? 'record' : 'records'}
        {pair.communicationTypes.length > 0 && <> ({pair.communicationTypes.map(humanize).join(', ')})</>}.</>,
      evidenceIds: pair.evidenceIds.slice(0, 3)
    });
  }
  if (graph && !pairs.length) points.push({ text: 'The available network records do not identify both participants in any exchange.' });
  const contact = [...stats.contacts].sort((a, b) => b.count - a.count)[0];
  if (contact) points.push({
    text: <><strong>Lead to review.</strong> {contact.contact} is {stats.contacts.filter(({ count }) => count === contact.count).length > 1
      ? 'among the most frequently recorded contact identifiers' : 'the most frequently recorded contact identifier'} ({contact.count.toLocaleString()} records).
      Check the context and corroborating evidence before attributing involvement.</>,
    evidenceIds: graph?.nodes.find((node) => node.label === contact.contact)?.evidenceIds.slice(0, 3)
  });
  if (graph?.truncated) points.push({ text: 'Participant pair counts cover the available network sample.' });
  return points;
}

function Summary({ stats }: { stats: Stats }) {
  return <div className="grid grid-cols-2 gap-3 xl:grid-cols-5">
    <Stat label="Communication records" value={stats.total.toLocaleString()} />
    <Stat label="Incoming" value={stats.incoming.toLocaleString()} />
    <Stat label="Outgoing" value={stats.outgoing.toLocaleString()} />
    <Stat label="Missed calls" value={stats.missed.toLocaleString()} />
    <Stat label="Recorded call duration" value={formatDuration(stats.totalCallDurationSeconds)} />
  </div>;
}

const hourLabel = (hour: number) => String(hour).padStart(2, '0') + ':00';
const heatColors = ['bg-slate-100', 'bg-indigo-100', 'bg-indigo-300', 'bg-indigo-500 text-white', 'bg-indigo-700 text-white'];

function Heatmap({ data, selected, onSelect }: {
  data: Cell[]; selected?: TimeBucket; onSelect: (bucket: TimeBucket) => void;
}) {
  const peak = Math.max(1, ...data.map(({ count }) => count));
  const values = new Map(data.map(({ dayOfWeek, hour, count }) => [dayOfWeek + ':' + hour, count]));
  return <CardBody className="space-y-2">
    <div className="overflow-x-auto">
      <table className="w-full min-w-[44rem] border-separate border-spacing-1 text-xs">
        <thead><tr><th scope="col" className="text-left">Day</th>
          {Array.from({ length: 24 }, (_, hour) => <th key={hour} scope="col" className="font-normal tabular-nums">{hour}</th>)}
        </tr></thead>
        <tbody>{DAYS.map((day, index) => <tr key={day}>
          <th scope="row" className="pr-2 text-left font-medium"><abbr className="no-underline" title={day}>{day.slice(0, 3)}</abbr></th>
          {Array.from({ length: 24 }, (_, hour) => {
            const dayOfWeek = index + 1;
            const count = values.get(dayOfWeek + ':' + hour) ?? 0;
            const level = Math.ceil(count / peak * 4);
            const label = day + ', ' + hourLabel(hour) + ' UTC, ' + count + ' record' + (count === 1 ? '' : 's');
            return <td key={hour}>
              <button type="button" aria-label={label} title={label} aria-pressed={selected?.dayOfWeek === dayOfWeek && selected.hour === hour}
                className={'block h-7 w-full min-w-5 rounded-sm tabular-nums hover:ring-2 hover:ring-indigo-500 aria-pressed:ring-2 aria-pressed:ring-slate-950 ' + heatColors[level]}
                onClick={() => onSelect({ dayOfWeek, hour })}>{count || ''}</button>
            </td>;
          })}
        </tr>)}</tbody>
      </table>
    </div>
    <div className="flex items-center justify-end gap-1.5 text-xs text-slate-600" aria-label="Heatmap scale from zero to highest observed frequency">
      <span>0</span>{heatColors.map((color, index) => <span key={index} className={'h-3 w-4 rounded-sm ' + color} aria-hidden />)}
      <span>{Math.max(0, ...data.map(({ count }) => count))} records</span>
    </div>
  </CardBody>;
}
