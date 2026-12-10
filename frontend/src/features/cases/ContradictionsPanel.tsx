import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState, type FormEvent } from 'react';
import { api } from '../../services/api';
import { friendlyError } from '../../services/errors';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader } from '../../components/ui/Card';
import { Alert, EmptyState, ErrorState, Spinner } from '../../components/ui/Feedback';
import { formatUtc } from '../../lib/format';
import { EvidenceDrawer } from '../evidence/EvidenceDrawer';

type Rule = 'LOCATION' | 'CALL_DURATION';
type Decision = 'INVESTIGATING' | 'RESOLVED' | 'DISMISSED';
type Choice = 'FIRST_RECORD' | 'SECOND_RECORD' | 'NEITHER_CONFIRMED';
type Citation = {
  evidenceId: number; fileId: number; recordRef: string; recordedAt: string; observation: string;
};
type Hypothesis = {
  choice: Choice; explanation: string; supportingEvidenceIds: number[]; conflictingEvidenceIds: number[];
  verificationStep: string;
};
type Finding = {
  key: string; rule: Rule; deviceName: string | null; deviceId: number;
  explanation: string; citations: Citation[]; hypotheses: Hypothesis[];
};
type Scan = {
  scannedRecords: number; eligibleRecords: number; recordLimitReached: boolean;
  findingLimitReached: boolean; findings: Finding[];
};
type Review = { id: number; decision: Decision; choice: Choice | null; note: string; reviewer: string; reviewedAt: string };
type History = { items: Review[]; hasNext: boolean };

const rules: Record<Rule, string> = { LOCATION: 'Location conflict', CALL_DURATION: 'Call duration conflict' };
const decisions: Record<Decision, string> = { INVESTIGATING: 'Investigating', RESOLVED: 'Resolved', DISMISSED: 'Dismissed' };
const choices: Record<Choice, string> = {
  FIRST_RECORD: 'First record', SECOND_RECORD: 'Second record', NEITHER_CONFIRMED: 'Neither confirmed'
};
const fieldClass = 'w-full rounded-md border border-slate-200 bg-white px-3 py-2 text-sm text-slate-900';

export function ContradictionsPanel({ caseId, canEdit }: { caseId: number; canEdit: boolean }) {
  const path = `/cases/${caseId}/contradictions`;
  const [selectedKey, setSelectedKey] = useState('');
  const [evidenceId, setEvidenceId] = useState<number | null>(null);
  const scan = useQuery({
    queryKey: ['contradictions', caseId],
    queryFn: async () => (await api.get<Scan>(path)).data
  });
  const data = scan.data;
  const selected = data?.findings.find((finding) => finding.key === selectedKey) ?? data?.findings[0];

  return (
    <Card>
      <CardHeader title="Evidence Contradiction & Investigation Hypothesis Engine"
        description="Review conflicting location and call records, compare explanations, and record your assessment."
        actions={<Button variant="secondary" size="sm" loading={scan.isFetching} onClick={() => void scan.refetch()}>Rescan evidence</Button>} />
      <CardBody className="space-y-4">
        {scan.isLoading && <Spinner label="Scanning case evidence" />}
        {scan.isError && <ErrorState message={friendlyError(scan.error)} onRetry={() => void scan.refetch()} />}
        {data && <>
          <p className="text-sm text-slate-600">
            {data.findings.length} {data.findings.length === 1 ? 'conflict' : 'conflicts'} · {data.eligibleRecords} eligible of {data.scannedRecords} location and call records scanned
          </p>
          {data.recordLimitReached && <Alert tone="warning">This scan covers the newest 5,000 location and call records.</Alert>}
          {data.findingLimitReached && <Alert tone="warning">This scan displays the first 100 conflicts.</Alert>}
          {!selected && <EmptyState title="No conflicts detected"
            description={data.eligibleRecords < 2
              ? 'Import more location or call records with precise timestamps and source details to compare.'
              : 'The eligible records produced no conflicts under the current location and call checks.'} />}
          {selected && <div className="grid gap-4 lg:grid-cols-[minmax(12rem,18rem)_1fr]">
            <ul className="record-scroll space-y-2" aria-label="Conflicts">
              {data.findings.map((finding) => <li key={finding.key}>
                <button type="button" aria-pressed={selected.key === finding.key}
                  className={`w-full rounded-md border px-3 py-2 text-left text-sm ${selected.key === finding.key ? 'border-slate-500 bg-slate-100' : 'border-slate-200 hover:bg-slate-50'}`}
                  onClick={() => setSelectedKey(finding.key)}>
                  <span className="block font-semibold text-slate-900">{rules[finding.rule]}</span>
                  <span className="block text-slate-600">{finding.deviceName || `Device ${finding.deviceId}`}</span>
                  <span className="block text-xs text-slate-500">{formatUtc(finding.citations[0].recordedAt)}</span>
                </button>
              </li>)}
            </ul>
            <div className="min-w-0 space-y-4">
              <section className="space-y-3 rounded-md border border-slate-200 p-4">
                <h3 className="font-semibold">{rules[selected.rule]}</h3>
                <p className="text-sm text-slate-600">{selected.explanation}</p>
                <div className="grid gap-2 md:grid-cols-2">
                  {selected.citations.map((citation, index) => <div key={citation.evidenceId} className="min-w-0 rounded-md border border-slate-200 p-3 text-sm">
                    <Button variant="secondary" size="sm" onClick={() => setEvidenceId(citation.evidenceId)}>
                      {index === 0 ? 'First record' : 'Second record'} · Evidence #{citation.evidenceId}
                    </Button>
                    <p className="mt-2 break-words">{citation.observation}</p>
                    <p className="text-slate-600">{formatUtc(citation.recordedAt)}</p>
                    <p className="mt-1 break-all text-xs text-slate-500">File #{citation.fileId} · {citation.recordRef}</p>
                  </div>)}
                </div>
              </section>
              <section className="space-y-2">
                <h3 className="font-semibold">Hypotheses to verify</h3>
                <p className="text-sm text-slate-600">Use independent evidence to decide which explanation fits.</p>
                <ul className="space-y-2">
                  {selected.hypotheses.map((hypothesis) => <li key={hypothesis.choice} className="space-y-2 rounded-md border border-slate-200 p-3 text-sm">
                    <p className="font-medium">{hypothesis.explanation}</p>
                    <div className="flex flex-wrap gap-x-3 gap-y-1">
                      {hypothesis.supportingEvidenceIds.map((id) => <button key={id} type="button" className="underline"
                        onClick={() => setEvidenceId(id)}>Supports · #{id}</button>)}
                      {hypothesis.conflictingEvidenceIds.map((id) => <button key={id} type="button" className="underline"
                        onClick={() => setEvidenceId(id)}>{hypothesis.supportingEvidenceIds.length ? 'Conflicts' : 'Verify'} · #{id}</button>)}
                    </div>
                    <p className="text-slate-600">{hypothesis.verificationStep}</p>
                  </li>)}
                </ul>
              </section>
              <ReviewSection key={selected.key} path={`${path}/${selected.key}/reviews`} canEdit={canEdit} />
            </div>
          </div>}
        </>}
      </CardBody>
      <EvidenceDrawer evidenceId={evidenceId} onClose={() => setEvidenceId(null)} onSelect={setEvidenceId} />
    </Card>
  );
}

function ReviewSection({ path, canEdit }: { path: string; canEdit: boolean }) {
  const formId = useId();
  const client = useQueryClient();
  const [page, setPage] = useState(0);
  const [decision, setDecision] = useState<Decision>('INVESTIGATING');
  const [choice, setChoice] = useState<Choice | ''>('');
  const [note, setNote] = useState('');
  const history = useQuery({
    queryKey: ['contradiction-reviews', path, page],
    queryFn: async () => (await api.get<History>(path, { params: { page } })).data
  });
  const review = useMutation({
    mutationFn: () => api.post<Review>(path, { decision, choice: choice || null, note: note.trim() }),
    onSuccess: async () => {
      setNote('');
      setPage(0);
      await client.invalidateQueries({ queryKey: ['contradiction-reviews', path] });
    }
  });

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!review.isPending) review.mutate();
  }

  return <section className="space-y-3 rounded-md border border-slate-200 p-4">
    <h3 className="font-semibold">Investigator review</h3>
    {canEdit && <form onSubmit={submit} className="space-y-3">
      <div className="grid gap-3 sm:grid-cols-2">
        <label className="space-y-1 text-sm" htmlFor={`${formId}-decision`}>Decision
          <select id={`${formId}-decision`} value={decision} className={fieldClass} onChange={(event) => {
            const next = event.target.value as Decision;
            setDecision(next);
            if (next === 'RESOLVED' && choice === 'NEITHER_CONFIRMED') setChoice('');
          }}>
            {Object.entries(decisions).map(([value, label]) => <option value={value} key={value}>{label}</option>)}
          </select>
        </label>
        <label className="space-y-1 text-sm" htmlFor={`${formId}-choice`}>Corroborated record
          <select id={`${formId}-choice`} value={choice} className={fieldClass} required={decision === 'RESOLVED'}
            onChange={(event) => setChoice(event.target.value as Choice | '')}>
            <option value="">Choose a record</option>
            <option value="FIRST_RECORD">First record</option>
            <option value="SECOND_RECORD">Second record</option>
            {decision !== 'RESOLVED' && <option value="NEITHER_CONFIRMED">Neither confirmed</option>}
          </select>
        </label>
      </div>
      <label className="block space-y-1 text-sm" htmlFor={`${formId}-note`}>Review note
        <textarea id={`${formId}-note`} rows={3} required maxLength={2000} className={fieldClass}
          value={note} onChange={(event) => setNote(event.target.value)} placeholder="Record what you checked and why you chose this decision." />
      </label>
      {review.isError && <Alert tone="danger">{friendlyError(review.error)}</Alert>}
      {review.isSuccess && <p role="status" className="text-sm text-slate-600">Review saved.</p>}
      <Button type="submit" size="sm" loading={review.isPending} disabled={!note.trim()}>Save review</Button>
    </form>}
    <h4 className="text-sm font-semibold">Review history</h4>
    {history.isLoading && <Spinner label="Loading history" />}
    {history.isError && <ErrorState message={friendlyError(history.error)} onRetry={() => void history.refetch()} />}
    {history.data?.items.length === 0 && <p className="text-sm text-slate-600">This conflict is awaiting review.</p>}
    {history.data && history.data.items.length > 0 && <>
      <ol className="record-scroll divide-y divide-slate-100" aria-label="Review history">
        {history.data.items.map((item) => <li key={item.id} className="space-y-1 py-2 text-sm">
          <p className="font-medium">{decisions[item.decision]}{item.choice && ` · ${choices[item.choice]}`}</p>
          <p className="whitespace-pre-wrap break-words">{item.note}</p>
          <p className="text-xs text-slate-600">{item.reviewer} · {formatUtc(item.reviewedAt)}</p>
        </li>)}
      </ol>
      {(page > 0 || history.data.hasNext) && <div className="flex gap-2">
        <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer reviews</Button>
        <Button variant="secondary" size="sm" disabled={!history.data.hasNext} onClick={() => setPage(page + 1)}>Older reviews</Button>
      </div>}
    </>}
  </section>;
}
