import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ChevronDown, UploadCloud } from 'lucide-react';
import { StatusBadge } from '../../components/ui/Badge';
import { Button } from '../../components/ui/Button';
import { Alert, ErrorState } from '../../components/ui/Feedback';
import { Field } from '../../components/ui/Input';
import { formatBytes } from '../../lib/format';
import { friendlyError } from '../../services/errors';
import { getBatchDeviceLinks, retryJob, uploadEvidenceFile } from '../../services/forensics';
import type { BatchDeviceLinksResult, CaseDetail, EvidenceFile } from '../../types/api';
import { EvidenceDrawer } from '../evidence/EvidenceDrawer';
import { ACCEPTED_EXTENSIONS, validateUpload } from './uploadValidation';

const MAX_FILES = 10;

const labels: Record<BatchDeviceLinksResult['pairs'][number]['groups'][number]['kind'], string> = {
  PHONE: 'Phone numbers',
  EMAIL: 'Email addresses',
  ACCOUNT: 'App accounts',
  WHATSAPP_GROUP: 'WhatsApp groups',
  MESSAGE: 'Matching messages',
  IMAGE_BYTES: 'Byte-verified images',
  VIDEO_BYTES: 'Byte-verified videos',
  REPORTED_IMAGE_HASH: 'Report-declared image hashes',
  REPORTED_VIDEO_HASH: 'Report-declared video hashes',
  WIFI_BSSID: 'Wi-Fi access points'
};

type UploadRow = { file: File; status: 'ready' | 'uploading' | 'stored' | 'rejected'; progress?: number; error?: string };
type Props = {
  caseId: number;
  canEdit: boolean;
  active: boolean;
  devices: CaseDetail['devices'];
  files: EvidenceFile[] | undefined;
  filesError: boolean;
  refreshFiles: () => void;
  refreshCase: () => void;
};

function storageKey(caseId: number) {
  return 'forensight.batch.' + caseId;
}

function recentBatch(caseId: number): number[] {
  try {
    const data: unknown = JSON.parse(sessionStorage.getItem(storageKey(caseId)) ?? '[]');
    return Array.isArray(data) ? data.filter((id): id is number => Number.isSafeInteger(id) && id > 0).slice(0, MAX_FILES) : [];
  } catch {
    return [];
  }
}

export function hasRecentBatch(caseId: number) {
  return recentBatch(caseId).length > 0;
}

export function BatchImport({ caseId, canEdit, active, devices, files, filesError, refreshFiles, refreshCase }: Props) {
  const [batchIds, setBatchIds] = useState(() => recentBatch(caseId));
  const [queue, setQueue] = useState<UploadRow[]>([]);
  const [selectionError, setSelectionError] = useState('');
  const [uploading, setUploading] = useState(false);
  const [evidenceId, setEvidenceId] = useState<number | null>(null);
  const input = useRef<HTMLInputElement>(null);
  const queryClient = useQueryClient();

  const selected = batchIds.flatMap((id) => files?.find((file) => file.id === id) ?? []);
  const waiting = selected.some((file) => file.processingStatus === 'PROCESSING' || file.processingStatus === 'RECEIVED'
    || file.latestJob?.status === 'QUEUED' || file.latestJob?.status === 'RUNNING');
  const complete = files !== undefined && selected.length > 0 && !waiting && !uploading;
  const processedSignature = selected.filter((file) => file.processingStatus === 'PROCESSED')
    .map((file) => file.id + ':' + file.latestJob?.id).join(',');
  useEffect(() => {
    if (!processedSignature) return;
    for (const key of [['case', caseId], ['evidence-search'], ['dashboard'], ['geospatial', caseId], ['communications', caseId], ['jobs']]) {
      void queryClient.invalidateQueries({ queryKey: key });
    }
  }, [processedSignature, caseId, queryClient]);

  const links = useQuery({
    queryKey: ['batch-device-links', caseId, ...selected.map((file) => [
      file.id, file.processingStatus, file.integrityStatus, file.latestJob?.id, file.latestJob?.status, file.lastVerifiedAt
    ])],
    queryFn: ({ signal }) => getBatchDeviceLinks(caseId, selected.map((file) => file.id), signal),
    enabled: active && complete,
    staleTime: Infinity
  });

  const retry = useMutation({ mutationFn: retryJob, onSuccess: refreshCase });

  function remember(ids: number[]) {
    setBatchIds(ids);
    try { sessionStorage.setItem(storageKey(caseId), JSON.stringify(ids)); } catch { /* Keep the in-page result. */ }
  }

  function choose(files: FileList | null) {
    const chosen = Array.from(files ?? []);
    setSelectionError(chosen.length > MAX_FILES ? 'Choose up to 10 files at a time.' : '');
    setQueue(chosen.length > MAX_FILES ? [] : chosen.map((file) => {
      const error = validateUpload(file);
      return error ? { file, status: 'rejected', error } : { file, status: 'ready' };
    }));
  }

  async function send(retryRejected: boolean) {
    const ids = new Set(retryRejected ? batchIds : []);
    const pending = queue.flatMap((row, index) =>
      ((retryRejected ? row.status === 'rejected' : row.status === 'ready') && !validateUpload(row.file)) ? [{ row, index }] : []);
    if (!pending.length) return;
    setUploading(true);
    if (!retryRejected) remember([]);
    const update = (index: number, patch: Partial<UploadRow>) => setQueue((old) =>
      old.map((item, offset) => offset === index ? { ...item, ...patch } : item));
    try {
      for (const { row, index } of pending) {
        update(index, { status: 'uploading', progress: 0, error: undefined });
        try {
          const result = await uploadEvidenceFile(caseId, row.file, undefined,
            (progress) => update(index, { progress }), true);
          ids.add(result.file.id);
          remember([...ids]);
          queryClient.setQueryData<EvidenceFile[]>(['evidence-files', caseId], (old) =>
            [result.file, ...(old ?? []).filter((file) => file.id !== result.file.id)]);
          update(index, { status: 'stored' });
          refreshCase();
        } catch (error) {
          update(index, { status: 'rejected', error: friendlyError(error) });
        }
      }
    } finally {
      setUploading(false);
      if (input.current) input.current.value = '';
    }
  }

  const rejected = queue.filter((row) => row.status === 'rejected');
  const pending = queue.filter((row) => row.status === 'ready' || row.status === 'uploading');
  const matched = links.data?.pairs ?? [];
  const deviceName = (id: number) => devices.find((device) => device.id === id)?.deviceName
    ?? selected.find((file) => file.deviceId === id)?.deviceName ?? 'Device #' + id;
  const fileName = (id: number) => selected.find((file) => file.id === id)?.originalFileName ?? 'File #' + id;

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!uploading) void send(false);
  }

  return (
    <div className="space-y-5">
      {canEdit && <form onSubmit={submit} className="space-y-3">
        <div className="flex flex-wrap items-start gap-3">
          <div className="min-w-0 flex-1 basis-64">
            <Field label="Extraction files" error={selectionError || undefined}
              hint="Choose up to 10 files. Each original is stored in this case and checked for shared evidence after processing.">
              {(props) => <input {...props} ref={input} type="file" multiple accept={ACCEPTED_EXTENSIONS.join(',')}
                disabled={uploading} onChange={(event) => choose(event.target.files)}
                className="block w-full text-sm text-slate-600 file:mr-3 file:rounded-md file:border-0 file:bg-slate-100 file:px-3 file:py-2 file:text-sm file:font-medium file:text-slate-700 hover:file:bg-slate-200" />}
            </Field>
          </div>
          <Button type="submit" className="sm:mt-6" disabled={!pending.length} loading={uploading}
            icon={<UploadCloud className="h-4 w-4" />}>
            {uploading ? 'Uploading files' : pending.length ? 'Import ' + pending.length + (pending.length === 1 ? ' file' : ' files') : 'Import files'}
          </Button>
        </div>
        {(pending.length > 0 || rejected.length > 0) && (
          <ul className="record-scroll max-h-48 divide-y divide-slate-200 rounded-lg border border-slate-200" aria-label="Upload queue">
            {queue.map((row, index) => row.status !== 'stored' && (
              <li className="flex flex-wrap justify-between gap-x-4 gap-y-0.5 px-3 py-2 text-sm" key={index}>
                <span className="min-w-0 break-all font-medium text-slate-800">{row.file.name}</span>
                <span className="text-xs text-slate-600">{row.status === 'uploading' ? 'Uploading ' + row.progress + '%' : formatBytes(row.file.size)}</span>
                {row.error && <span className="basis-full text-xs text-red-700">{row.error}</span>}
              </li>
            ))}
          </ul>
        )}
        {!uploading && !pending.length && rejected.some((row) => !validateUpload(row.file)) && (
          <Button variant="secondary" size="sm" onClick={() => void send(true)}>Retry failed uploads</Button>
        )}
      </form>}

      {(selected.length > 0 || batchIds.length > 0) && (
        <section className="space-y-3 border-t border-slate-200 pt-4" aria-label="Batch devices">
          <h3 className="font-semibold text-slate-950">Devices in this batch</h3>
          {filesError && <ErrorState message="The batch status could not be loaded." onRetry={refreshFiles} />}
          {!filesError && files === undefined && <p role="status" className="text-sm text-slate-600">Loading batch files…</p>}
          {files && selected.length < batchIds.length && <p role="status" className="text-sm text-slate-600">Some saved batch files are no longer available.</p>}
          <ul className="record-scroll max-h-72 divide-y divide-slate-200 rounded-lg border border-slate-200"
            tabIndex={0} aria-label="Processed and queued devices">
            {selected.map((item) => {
              const device = devices.find((entry) => entry.id === item.deviceId);
              const job = item.latestJob;
              const integrityIssue = item.integrityStatus === 'MISSING' || item.integrityStatus === 'MISMATCH';
              return (
                <li key={item.id} className="flex flex-wrap items-start justify-between gap-2 px-3 py-2.5">
                  <div className="min-w-0 flex-1 basis-52">
                    {item.deviceId ? <Link className="link break-words text-sm font-medium" to={'/devices/' + item.deviceId}>{deviceName(item.deviceId)}</Link>
                      : <p className="break-all text-sm font-medium text-slate-900">{item.originalFileName}</p>}
                    <p className="break-words text-xs text-slate-600">
                      {item.deviceId ? item.originalFileName + ' · ' : ''}
                      {device?.operatingSystem ? device.operatingSystem + ' · ' : ''}
                      {device?.imei ? 'IMEI ' + device.imei + ' · ' : ''}
                      {item.processingStatus === 'PROCESSED' ? item.recordsExtracted + ' new records' : job?.stage ?? 'Queued'}
                      {item.duplicatesSkipped ? ' · ' + item.duplicatesSkipped + ' duplicates' : ''}
                    </p>
                    {job?.errorMessage && <p className="mt-1 break-words text-xs text-red-700">{job.errorMessage}</p>}
                    {integrityIssue && <p className="mt-1 text-xs text-red-700">Excluded from comparison after the integrity check failed.</p>}
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <StatusBadge value={item.processingStatus} />
                    {canEdit && job?.canRetry && <Button variant="secondary" size="sm" disabled={retry.isPending}
                      onClick={() => retry.mutate(job.id)}>Retry processing</Button>}
                  </div>
                </li>
              );
            })}
          </ul>
          {retry.isError && <Alert tone="danger">{friendlyError(retry.error)}</Alert>}
        </section>
      )}

      {batchIds.length > 0 && <section className="border-t border-slate-200 pt-4" aria-label="Shared evidence">
        <h3 className="font-semibold text-slate-950">Shared evidence</h3>
        <div aria-live="polite" className="mt-1 text-sm text-slate-600">
          {uploading || waiting ? 'Comparison starts automatically once the selected files finish processing.'
            : complete && links.isFetching ? 'Comparing evidence across devices…' : null}
          {complete && links.isError && <ErrorState message={friendlyError(links.error)} onRetry={() => void links.refetch()} />}
          {complete && links.data && (
            <p>{links.data.comparedDeviceIds.length < 2 ? 'At least two distinct, successfully processed devices are needed for comparison.'
              : matched.length ? matched.length + (matched.length === 1 ? ' device pair shares' : ' device pairs share') + ' evidence. These matches are investigative leads.'
                : 'No shared evidence found in the selected reports for ' + links.data.comparedDeviceIds.length + ' devices.'}
              {links.data.excludedFileIds.length > 0 && ' ' + links.data.excludedFileIds.length + ' file(s) were excluded.'}
            </p>
          )}
        </div>
        {complete && matched.length > 0 && (
          <div className="record-scroll mt-3 max-h-[30rem] divide-y divide-slate-200 rounded-lg border border-slate-200"
            tabIndex={0} aria-label="Device pairs with shared evidence">
            {matched.map((pair) => (
              <details key={pair.firstDeviceId + ':' + pair.secondDeviceId} className="group">
                <summary className="flex cursor-pointer list-none items-center justify-between gap-3 px-3 py-2.5">
                  <span className="min-w-0">
                    <span className="block break-words text-sm font-medium text-slate-900">
                      {deviceName(pair.firstDeviceId)} <span className="text-slate-500">↔</span> {deviceName(pair.secondDeviceId)}
                    </span>
                    <span className="block text-xs text-slate-600">{pair.groups.map((group) => group.count + ' × ' + labels[group.kind].toLowerCase()).join(' · ')}</span>
                  </span>
                  <ChevronDown className="h-4 w-4 shrink-0 text-slate-500 group-open:rotate-180" aria-hidden />
                </summary>
                <div className="space-y-3 border-t border-slate-200 px-3 py-3">
                  {pair.groups.map((group) => (
                    <div key={group.kind}>
                      <h4 className="text-xs font-semibold text-slate-700">{labels[group.kind]} ({group.count})</h4>
                      <ul className="mt-1 space-y-2">
                        {group.examples.map((match, index) => (
                          <li key={index} className="text-xs">
                            <p className="break-all text-slate-700">{match.detail}</p>
                            <div className="mt-0.5 flex flex-wrap gap-x-3 gap-y-1">
                              {[match.first, match.second].map((citation) => (
                                <button key={citation.evidenceId} type="button" className="link break-all text-left"
                                  title={citation.sourceRecordRef ?? undefined}
                                  onClick={() => setEvidenceId(citation.evidenceId)}>
                                  {fileName(citation.fileId)} · Record #{citation.evidenceId}
                                </button>
                              ))}
                            </div>
                          </li>
                        ))}
                      </ul>
                      {group.count > group.examples.length && <p className="mt-1 text-xs text-slate-500">Showing {group.examples.length} examples.</p>}
                    </div>
                  ))}
                </div>
              </details>
            ))}
          </div>
        )}
      </section>}
      <EvidenceDrawer evidenceId={evidenceId} onClose={() => setEvidenceId(null)} onSelect={setEvidenceId} />
    </div>
  );
}
