import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router-dom';
import type { ReactNode } from 'react';
import { CasePicker, useCasePickerOptions } from '../../components/common/CasePicker';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader } from '../../components/ui/Card';
import { EmptyState, ErrorState, Skeleton } from '../../components/ui/Feedback';
import { Field, Input, Select } from '../../components/ui/Input';
import { PageHeader } from '../../components/ui/PageHeader';
import { friendlyError } from '../../services/errors';
import { utcInputToIso } from '../../lib/format';
import { getCase } from '../../services/forensics';
import type { CaseDetail } from '../../types/api';

export type Scope = { caseId: number; devices: CaseDetail['devices']; initialDevice: string; canEdit: boolean; incident: string; initialSearch: string };
export type Count = { label: string; count: number };

export function InvestigationPage({ title, description, children, autoSelectFirst = false }: {
  title: string; description: string; children: (scope: Scope) => ReactNode; autoSelectFirst?: boolean;
}) {
  const [params, setParams] = useSearchParams();
  const id = Number(params.get('caseId'));
  const useDefault = autoSelectFirst && !params.has('caseId');
  const available = useCasePickerOptions(useDefault);
  const caseId = Number.isSafeInteger(id) && id > 0 ? id : useDefault ? available.data?.items[0]?.id : undefined;
  const detail = useQuery({ queryKey: ['case', caseId], queryFn: () => getCase(caseId!), enabled: caseId !== undefined });
  return <>
    <PageHeader title={title} description={description}
      back={caseId ? { to: '/cases/' + caseId, label: 'Back to case' } : undefined}
      actions={<CasePicker value={caseId} className="w-full sm:w-72" onChange={(next) =>
        setParams(next || autoSelectFirst ? { caseId: next ? String(next) : '' } : {}, { replace: true })} />} />
    {!caseId && (useDefault && available.isLoading ? <Skeleton className="h-32" />
      : <Card><EmptyState title="Select a case" description="Choose a case to investigate evidence from its registered devices." /></Card>)}
    {caseId && <QueryBody query={detail}>{(data) => children({
      caseId, devices: data.devices, canEdit: data.canEdit,
      initialDevice: data.devices.some((device) => String(device.id) === params.get('deviceId')) ? params.get('deviceId')! : '',
      incident: params.get('incident') ?? '', initialSearch: params.get('search') ?? ''
    })}</QueryBody>}
  </>;
}

export function QueryBody<T>({ query, children }: {
  query: { isError: boolean; error: unknown; data?: T; refetch: () => unknown };
  children: (data: T) => ReactNode;
}) {
  if (query.isError) return <ErrorState message={friendlyError(query.error)} onRetry={() => void query.refetch()} />;
  if (query.data === undefined) return <div role="status" aria-label="Loading" className="p-4"><Skeleton className="h-32" /></div>;
  return <>{children(query.data)}</>;
}

export function DeviceField({ value, devices, onChange }: { value: string; devices: Scope['devices']; onChange: (value: string) => void }) {
  return <Field label="Device">{(props) => <Select {...props} value={value} onChange={(event) => onChange(event.target.value)}>
    <option value="">All devices</option>
    {devices.map((device) => <option key={device.id} value={device.id}>{device.deviceName}</option>)}
  </Select>}</Field>;
}

export function UtcField({ label, value, onChange }: { label: string; value: string; onChange: (value: string) => void }) {
  return <Field label={label + ' (UTC)'}>{(props) => <Input {...props} type="datetime-local" step={1} value={value}
    onChange={(event) => onChange(event.target.value)} />}</Field>;
}

export const toUtc = utcInputToIso;

export function NumberField({ label, value, min, max, step = 1, onChange }: {
  label: string; value: number; min: number; max: number; step?: number; onChange: (value: number) => void;
}) {
  return <Field label={label}>{(props) => <Input {...props} key={value} type="number" min={min} max={max} step={step}
    defaultValue={value} onBlur={(event) => {
      const next = event.target.valueAsNumber;
      if (Number.isFinite(next) && event.target.validity.valid) onChange(next);
      else event.target.value = String(value);
    }} onKeyDown={(event) => { if (event.key === 'Enter') event.currentTarget.blur(); }} />}</Field>;
}

export function EvidenceLinks({ ids, onOpen }: { ids: number[]; onOpen: (id: number) => void }) {
  return ids.length ? <div className="mt-2 flex flex-wrap items-center gap-1.5">
    <span className="text-xs text-slate-500">Evidence</span>
    {[...new Set(ids)].map((id) => <button key={id} type="button" className="link rounded border border-slate-200 px-2 py-1 text-xs"
      aria-label={'Open evidence ' + id} onClick={() => onOpen(id)}>#{id}</button>)}
  </div> : null;
}

export function WorkflowLinks({ caseId, deviceId, links }: { caseId: number; deviceId?: string; links: { to: string; label: string }[] }) {
  const query = new URLSearchParams({ caseId: String(caseId) });
  if (deviceId) query.set('deviceId', deviceId);
  return <nav aria-label="Investigation tools" className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
    {links.map(({ to, label }) => <Link className="link" key={to} to={to + '?' + query.toString()}>{label}</Link>)}
  </nav>;
}

export function CountChart({ title, entries, onSelect, selected }: { title: string; entries: Count[]; onSelect?: (label: string) => void; selected?: string }) {
  const max = Math.max(1, ...entries.map(({ count }) => count));
  return <Card><CardHeader title={title} />
    {!entries.length ? <EmptyState title="No activity in this scope" /> :
      <CardBody className="max-h-72 space-y-2 overflow-y-auto">
        {entries.map(({ label, count }) => {
          const row = <>
            <span className="flex min-w-0 items-start justify-between gap-2 text-xs"><span className="break-all">{label}</span><span className="tabular-nums">{count.toLocaleString()}</span></span>
            <span className="block h-1.5 rounded bg-slate-100" aria-hidden><span className="block h-full rounded bg-indigo-500" style={{ width: (count / max * 100) + '%' }} /></span>
          </>;
          return onSelect ? <button type="button" key={label} aria-pressed={selected === label} onClick={() => onSelect(label)}
            className="block w-full space-y-1 rounded p-1 text-left hover:bg-slate-100 aria-pressed:bg-indigo-100">{row}</button> :
            <div key={label} className="space-y-1">{row}</div>;
        })}
      </CardBody>}
  </Card>;
}

export function ResetButton({ onClick }: { onClick: () => void }) {
  return <Button type="button" variant="secondary" onClick={onClick}>Reset filters</Button>;
}

export function formatDuration(seconds?: number | null) {
  if (seconds == null) return '—';
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds % 3600 / 60);
  const remainder = Math.floor(seconds % 60);
  return [hours > 0 && hours + ' h', minutes > 0 && minutes + ' min', remainder > 0 && remainder + ' s'].filter(Boolean).join(' ') || '0 s';
}
