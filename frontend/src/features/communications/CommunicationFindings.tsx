import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader, KeyValueList } from '../../components/ui/Card';
import { StatusBadge } from '../../components/ui/Badge';
import { Alert, EmptyState } from '../../components/ui/Feedback';
import { Field, Select, Textarea } from '../../components/ui/Input';
import { Pagination, Table, Td, Th, Tr } from '../../components/ui/Table';
import { useToast } from '../../components/ui/Toast';
import { formatUtc, humanize } from '../../lib/format';
import { friendlyError } from '../../services/errors';
import { CountChart, EvidenceLinks, formatDuration, NumberField, QueryBody, toUtc, UtcField } from '../investigation/common';
import { communications, reviewStatuses, type Anomaly, type Filters, type ReviewStatus, type Stats } from './communicationsApi';

type PanelProps = { caseId: number; filters: Filters; deviceLabel: (id: number) => string; onOpen: (id: number) => void };
const formatValue = (value: string | number | null) => typeof value === 'number' ? value.toLocaleString(undefined, { maximumFractionDigits: 3 }) : value;

export function BehavioralPatterns({ caseId, filters, deviceLabel, onOpen }: PanelProps) {
  const [baseline, setBaseline] = useState(30);
  const [recent, setRecent] = useState(7);
  const query = useQuery({ queryKey: ['communications', caseId, filters, 'behavior', baseline, recent],
    queryFn: ({ signal }) => communications.behavior(caseId, filters, baseline, recent, signal) });
  return <Card><CardHeader title="Behavioral patterns" description="Compare recent communication activity with an earlier evidence baseline." />
    <CardBody className="space-y-4">
      <div className="grid max-w-2xl gap-3 sm:grid-cols-2">
        <NumberField label="Baseline length (days)" value={baseline} min={3} max={365} onChange={setBaseline} />
        <NumberField label="Recent window (days)" value={recent} min={1} max={90} onChange={setRecent} />
      </div>
      <QueryBody query={query}>{(data) => <>
        {data.baselineStart && <p className="text-xs text-slate-500">Baseline starts {formatUtc(data.baselineStart)}. Recent window runs from {formatUtc(data.recentStart)} to {formatUtc(data.end)}.</p>}
        {!data.sufficientData ? <EmptyState title="Insufficient evidence for a baseline" description="A comparison requires dated activity in both windows." /> :
          !data.findings.length ? <EmptyState title="No behavioral changes detected" /> :
          <ul className="record-scroll space-y-3" tabIndex={0} aria-label="Behavioral patterns">{data.findings.map((item, index) => <li key={item.type + ':' + item.deviceId + ':' + index} className="rounded-lg border border-slate-200 p-4">
            <h3 className="font-semibold">{humanize(item.type)} <span className="text-sm font-normal text-slate-600">{item.deviceId == null ? 'Selected scope' : deviceLabel(item.deviceId)}</span></h3>
            <p className="my-2 text-sm">{item.description}</p>
            <KeyValueList items={[{ label: 'Observed', value: formatValue(item.observedValue) }, { label: 'Baseline', value: formatValue(item.expectedBaseline) }]} />
            <EvidenceLinks ids={item.evidenceIds} onOpen={onOpen} />
          </li>)}</ul>}
      </>}</QueryBody>
    </CardBody>
  </Card>;
}

export function Anomalies({ caseId, filters, canEdit, deviceLabel, onOpen }: PanelProps & { canEdit: boolean }) {
  const [baseline, setBaseline] = useState(30);
  const [sensitivity, setSensitivity] = useState(10);
  const [page, setPage] = useState(0);
  const [runMessage, setRunMessage] = useState('');
  const queryClient = useQueryClient();
  const toast = useToast();
  const queryKey = ['communication-anomalies', caseId];
  const query = useQuery({ queryKey: [...queryKey, filters, page], queryFn: ({ signal }) => communications.anomalies(caseId, filters, page, 10, signal) });
  const detect = useMutation({
    mutationFn: () => communications.detect(caseId, filters, sensitivity / 100, baseline),
    onSuccess: (result) => {
      setRunMessage(result.sufficientData
        ? 'Detection completed using ' + humanize(result.method) + '. Findings returned: ' + result.anomalies.length + '.'
        : 'The selected evidence scope has insufficient dated activity for anomaly detection.');
      setPage(0);
      void queryClient.invalidateQueries({ queryKey });
    },
    onError: (error) => toast.error(friendlyError(error))
  });
  const settings = canEdit && <div className="grid items-end gap-3 sm:grid-cols-[1fr_1fr_auto]">
    <NumberField label="Anomaly sensitivity (%)" value={sensitivity} min={1} max={50} onChange={setSensitivity} />
    <NumberField label="Baseline length (days)" value={baseline} min={5} max={365} onChange={setBaseline} />
    <Button loading={detect.isPending} onClick={() => { setRunMessage(''); detect.mutate(); }}>Detect anomalies</Button>
  </div>;
  return <Card><CardHeader title="Communication anomaly review" description="Anomaly scores help prioritize patterns for investigator review." />
    <CardBody className="space-y-4">
      {settings}
      {runMessage && <Alert>{runMessage}</Alert>}
      <QueryBody query={query}>{(data) => data.content.length ? <>
        <ul className="record-scroll space-y-3" tabIndex={0} aria-label="Communication anomalies">{data.content.map((anomaly) => <li key={anomaly.id} className="rounded-lg border border-slate-200 p-4">
          <AnomalyDetails anomaly={anomaly} deviceLabel={deviceLabel} onOpen={onOpen} />
          <ReviewHistory anomalyId={anomaly.id} caseId={caseId} />
          {canEdit && <AnomalyReview key={[anomaly.id, anomaly.reviewedAt, anomaly.status].join(':')} anomaly={anomaly} caseId={caseId}
            onSaved={() => { void queryClient.invalidateQueries({ queryKey }); void queryClient.invalidateQueries({ queryKey: ['communications', caseId] }); }} />}
        </li>)}</ul>
        <Pagination {...data} onPage={setPage} />
      </> : <EmptyState title="No saved anomalies in this scope" description={canEdit ? 'Run anomaly detection or broaden the evidence filters.' : undefined} />}</QueryBody>
    </CardBody>
  </Card>;
}

function AnomalyDetails({ anomaly, deviceLabel, onOpen }: Pick<PanelProps, 'deviceLabel' | 'onOpen'> & { anomaly: Anomaly }) {
  return <>
    <div className="flex flex-wrap items-center gap-2">
      <h3 className="font-semibold">{humanize(anomaly.type)}</h3>
      <StatusBadge value={anomaly.status} label={humanize(anomaly.status)} />
    </div>
    <p className="my-2 text-sm">{anomaly.explanation}</p>
    <KeyValueList columns={3} items={[
      { label: 'Device', value: deviceLabel(anomaly.deviceId) },
      { label: 'Evidence window', value: formatUtc(anomaly.windowStart) + ' → ' + formatUtc(anomaly.windowEnd) },
      { label: 'Detected', value: formatUtc(anomaly.detectedAt) },
      { label: 'Score', value: formatValue(anomaly.score) },
      { label: 'Observed', value: formatValue(anomaly.observedValue) },
      { label: 'Expected baseline', value: formatValue(anomaly.expectedBaseline) },
      { label: 'Method', value: humanize(anomaly.method) },
      ...(anomaly.reviewedAt ? [{ label: 'Reviewed', value: formatUtc(anomaly.reviewedAt) + (anomaly.reviewedBy ? ' · ' + anomaly.reviewedBy : '') }] : [])
    ]} />
    {anomaly.notes && <p className="mt-2 whitespace-pre-wrap break-words text-sm"><strong>Review notes</strong> {anomaly.notes}</p>}
    <EvidenceLinks ids={anomaly.evidenceIds} onOpen={onOpen} />
  </>;
}

function ReviewHistory({ anomalyId, caseId }: { anomalyId: number; caseId: number }) {
  const [open, setOpen] = useState(false);
  const history = useQuery({ queryKey: ['communication-anomalies', caseId, 'reviews', anomalyId], enabled: open,
    queryFn: ({ signal }) => communications.reviews(caseId, anomalyId, signal) });
  return <details className="mt-4 text-sm" onToggle={(event) => setOpen(event.currentTarget.open)}>
    <summary className="link cursor-pointer">Review history</summary>
    {open && <QueryBody query={history}>{(entries) => entries.length ? <ol className="record-scroll mt-2 space-y-2" tabIndex={0} aria-label="Anomaly review history">
      {entries.map((entry, index) => <li key={index} className="border-l-2 border-slate-200 pl-3">
        <p>{humanize(entry.previousStatus)} → {humanize(entry.status)} · {entry.reviewedBy}</p>
        <p className="text-xs text-slate-600">{formatUtc(entry.reviewedAt)}</p>
        {entry.notes && <p className="whitespace-pre-wrap break-words">{entry.notes}</p>}
      </li>)}
    </ol> : <p className="mt-2 text-slate-600">No review decisions recorded.</p>}</QueryBody>}
  </details>;
}

function AnomalyReview({ anomaly, caseId, onSaved }: { anomaly: Anomaly; caseId: number; onSaved: () => void }) {
  const [status, setStatus] = useState(anomaly.status);
  const [notes, setNotes] = useState(anomaly.notes ?? '');
  const toast = useToast();
  const mutation = useMutation({
    mutationFn: () => communications.review(caseId, anomaly.id, status, notes),
    onSuccess: () => { toast.success('Anomaly review saved.'); onSaved(); },
    onError: (error) => toast.error(friendlyError(error))
  });
  return <details className="mt-4 border-t border-slate-200 pt-3">
    <summary className="link cursor-pointer text-sm">Edit review</summary>
    <form className="mt-3 grid items-start gap-3 sm:grid-cols-[12rem_1fr_auto]" onSubmit={(event) => {
      event.preventDefault(); mutation.mutate();
    }}>
      <Field label="Review status">{(props) => <Select {...props} value={status} onChange={(event) => setStatus(event.target.value as ReviewStatus)}>
        {reviewStatuses.map((item) => <option key={item} value={item}>{humanize(item)}</option>)}
      </Select>}</Field>
      <Field label="Investigator notes">{(props) => <Textarea {...props} value={notes} maxLength={2000} onChange={(event) => setNotes(event.target.value)} />}</Field>
      <Button type="submit" className="mt-6" loading={mutation.isPending} disabled={status === anomaly.status && notes === (anomaly.notes ?? '')}>Save review</Button>
    </form>
  </details>;
}

export function IncidentComparison({ caseId, filters, initialIncident, deviceLabel, onOpen }: PanelProps & { initialIncident: string }) {
  const initial = new Date(initialIncident);
  const initialInput = Number.isFinite(initial.getTime()) ? initial.toISOString().slice(0, 19) : '';
  const [time, setTime] = useState(initialInput);
  const [before, setBefore] = useState(24);
  const [after, setAfter] = useState(24);
  const incident = toUtc(time);
  const query = useQuery({ queryKey: ['communications', caseId, filters, 'incident', incident, before, after], enabled: Boolean(incident),
    queryFn: ({ signal }) => communications.incident(caseId, filters, incident!, before, after, signal) });
  return <Card><CardHeader title="Incident comparison" description="Compare communication activity in the windows before and after a selected timestamp." />
    <CardBody className="space-y-4">
      <div className="grid max-w-4xl gap-3 sm:grid-cols-3">
        <UtcField label="Incident time" value={time} onChange={setTime} />
        <NumberField label="Hours before incident" value={before} min={1} max={2160} onChange={setBefore} />
        <NumberField label="Hours after incident" value={after} min={1} max={2160} onChange={setAfter} />
      </div>
      {!incident ? <EmptyState title="Choose an incident timestamp" description="Enter a time in UTC or open an event from the investigation timeline." /> :
        <QueryBody query={query}>{(data) => <>
          <p className="text-sm text-slate-600">Incident at {formatUtc(data.incident)}. Windows are {before} h before and {after} h after.</p>
          <ComparisonTable before={data.before} after={data.after} />
          <CountChart title="Communication volume" entries={[{ label: 'Before', count: data.before.total }, { label: 'After', count: data.after.total }]} />
          <div className="grid gap-4 sm:grid-cols-2">
            <CountChart title="Application usage before" entries={data.before.applications} />
            <CountChart title="Application usage after" entries={data.after.applications} />
            <CountChart title="Active contacts before" entries={data.before.contacts.map(({ contact, count }) => ({ label: contact, count }))} />
            <CountChart title="Active contacts after" entries={data.after.contacts.map(({ contact, count }) => ({ label: contact, count }))} />
          </div>
          <div><h3 className="font-semibold">New contacts after the incident</h3>
            <p className="mt-1 break-all text-sm text-slate-600">{data.newContacts.length ? data.newContacts.join(', ') : 'No new contacts in this scope.'}</p></div>
          {data.devices.length > 0 && <div>
            <h3 className="mb-2 font-semibold">Activity by device</h3>
            <Table label="Before and after by device" minWidth={520}><thead><tr><Th>Device</Th><Th>Before</Th><Th>After</Th></tr></thead>
              <tbody>{data.devices.map((item) => <Tr key={item.deviceId}>
                <Td>{item.deviceName || deviceLabel(item.deviceId)}</Td><Td>{item.before}</Td><Td>{item.after}</Td>
              </Tr>)}</tbody></Table>
          </div>}
          <div><h3 className="font-semibold">Supporting records</h3>
            {data.evidenceIds.length ? <EvidenceLinks ids={data.evidenceIds} onOpen={onOpen} /> : <p className="mt-1 text-sm text-slate-600">No evidence references for this window.</p>}</div>
          <div><h3 className="font-semibold">Saved anomalies in the comparison windows</h3>
            {data.anomalies.length ? <ul className="record-scroll mt-2 space-y-3" tabIndex={0} aria-label="Incident anomalies">{data.anomalies.map((anomaly) => <li key={anomaly.id}
              className="rounded-lg border border-slate-200 p-4"><AnomalyDetails anomaly={anomaly} deviceLabel={deviceLabel} onOpen={onOpen} /></li>)}</ul> :
              <p className="mt-1 text-sm text-slate-600">No saved anomalies in this window.</p>}
          </div>
        </>}</QueryBody>}
    </CardBody>
  </Card>;
}

function ComparisonTable({ before, after }: { before: Stats; after: Stats }) {
  const rows = [
    ['Communication records', before.total, after.total],
    ['Incoming', before.incoming, after.incoming],
    ['Outgoing', before.outgoing, after.outgoing],
    ['Missed calls', before.missed, after.missed],
    ['Recorded call duration', formatDuration(before.totalCallDurationSeconds), formatDuration(after.totalCallDurationSeconds)]
  ];
  return <Table label="Incident measures" minWidth={450}><thead><tr><Th>Measure</Th><Th>Before</Th><Th>After</Th></tr></thead>
    <tbody>{rows.map(([label, first, second]) => <Tr key={label}><Td>{label}</Td><Td>{first}</Td><Td>{second}</Td></Tr>)}</tbody></Table>;
}
