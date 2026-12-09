import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Link2, Network } from 'lucide-react';
import { Card, CardBody, CardHeader } from '../../components/ui/Card';
import { Button } from '../../components/ui/Button';
import { StatusBadge } from '../../components/ui/Badge';
import { NarrativeSummary } from '../investigation/NarrativeSummary';
import type { CaseRelationshipComparison, ComparisonCase, ComparisonEvidence, ComparisonSignal, InvestigationNarrative } from '../../types/api';

const signalLabels: Record<ComparisonSignal['type'], string> = {
  EXACT_IDENTIFIER: 'Exact identifier',
  POSSIBLE_IDENTITY: 'Possible identity link',
  CORROBORATED_COMMUNICATION: 'Corroborated communication'
};

export function ComparisonSummary({ comparison, onOpenEvidence, showFullGraph, onToggleGraph, narrative }: {
  comparison: CaseRelationshipComparison;
  onOpenEvidence: (id: number) => void;
  showFullGraph: boolean;
  onToggleGraph: () => void;
  narrative?: InvestigationNarrative;
}) {
  const [selected, setSelected] = useState(0);
  const { first, second, firstRecords, secondRecords, totalSignals, exactSignals, signals } = comparison;
  const signal = signals[selected] ?? signals[0];
  const inferred = totalSignals - exactSignals;

  return (
    <Card>
      <CardHeader title="Relationship summary"
        description={`${totalSignals.toLocaleString()} cross-case ${totalSignals === 1 ? 'signal' : 'signals'} across ${(firstRecords + secondRecords).toLocaleString()} records.`}
        actions={<Button size="sm" variant="secondary" icon={<Network className="h-4 w-4" aria-hidden />}
          aria-expanded={showFullGraph} onClick={onToggleGraph}>
          {showFullGraph ? 'Hide full graph' : 'View full graph'}
        </Button>} />
      <CardBody className="space-y-4">
        <NarrativeSummary narrative={narrative} onOpenEvidence={onOpenEvidence} />
        <div role="group" aria-label="Cross-case connection map" className="comparison-map" data-linked={Boolean(signal)} data-basis={signal?.basis}>
          <CaseNode investigation={first} records={firstRecords} />
          <div className="comparison-map-center">
            <span className="relative z-[1] inline-flex max-w-full items-center gap-2 rounded-full border border-slate-300 bg-white px-3 py-2 text-xs font-semibold text-slate-800">
              <Link2 className="h-4 w-4 shrink-0" aria-hidden />{signal?.label ?? 'No shared signal'}
            </span>
          </div>
          <CaseNode investigation={second} records={secondRecords} />
        </div>

        {!signal ? <div className="rounded-xl border border-slate-200 bg-slate-50 p-4">
          <h3 className="text-sm font-semibold text-slate-950">{firstRecords && secondRecords
            ? 'These cases are not related based on the available evidence.' : 'Insufficient evidence to assess a relationship.'}</h3>
          <p className="mt-1 text-sm text-slate-600">No exact identifiers, corroborated communications, or possible identity links were found between these cases.</p>
        </div> : <>
          <p className="text-sm text-slate-700">
            {exactSignals} exact {exactSignals === 1 ? 'identifier' : 'identifiers'} · {inferred} inferred {inferred === 1 ? 'signal' : 'signals'}
            {signals.length < totalSignals ? ` · Showing ${signals.length} of ${totalSignals}` : ''}
          </p>
          {signals.length > 1 && <ul aria-label="Cross-case signals" tabIndex={0} className="record-scroll flex flex-wrap gap-2">
            {signals.map((item, index) => (
              <li key={item.type + ':' + item.label}>
                <button type="button" aria-pressed={index === selected} onClick={() => setSelected(index)}
                  className="rounded-full border border-slate-300 px-3 py-1.5 text-xs font-medium hover:bg-slate-100 aria-pressed:border-slate-900 aria-pressed:bg-slate-900 aria-pressed:text-white">
                  {item.label}
                </button>
              </li>
            ))}
          </ul>}
          <div className="rounded-xl border border-slate-200 p-4">
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="text-sm font-semibold">{signalLabels[signal.type]}</h3>
              <StatusBadge value={signal.basis} label={signal.basis === 'VERIFIED_RECORD' ? 'Recorded in both cases' : 'Inferred'} />
            </div>
            <p className="mt-1 text-sm text-slate-700">{signal.explanation}</p>
            <div className="mt-3 grid gap-4 border-t border-slate-200 pt-3 sm:grid-cols-2">
              <CaseCitations investigation={first} evidence={signal.firstEvidence} onOpenEvidence={onOpenEvidence} />
              <CaseCitations investigation={second} evidence={signal.secondEvidence} onOpenEvidence={onOpenEvidence} />
            </div>
          </div>
          <p className="text-xs text-slate-600">These signals support follow-up. Attribution, intent, and any connection between the incidents require independent evidence.</p>
        </>}
      </CardBody>
    </Card>
  );
}

function CaseNode({ investigation, records }: { investigation: ComparisonCase; records: number }) {
  return (
    <div className="relative z-[1] min-w-0 rounded-xl border border-slate-200 bg-white px-4 py-3">
      <p className="mono text-slate-600">{investigation.caseNumber}</p>
      <Link className="link mt-0.5 block break-words text-sm" to={`/cases/${investigation.id}`}>{investigation.title}</Link>
      <p className="mt-1 text-xs text-slate-600">{records.toLocaleString()} records examined</p>
    </div>
  );
}

function CaseCitations({ investigation, evidence, onOpenEvidence }: {
  investigation: ComparisonCase;
  evidence: ComparisonEvidence;
  onOpenEvidence: (id: number) => void;
}) {
  return (
    <div>
      <p className="mb-1.5 text-xs font-semibold text-slate-700">
        {investigation.caseNumber} · {evidence.count.toLocaleString()} supporting {evidence.count === 1 ? 'record' : 'records'}
      </p>
      <div className="flex flex-wrap gap-1">
        {evidence.evidenceIds.map((id) => <button key={id} type="button" onClick={() => onOpenEvidence(id)}
          aria-label={`Open evidence ${id} from ${investigation.caseNumber}`}
          className="mono rounded border border-slate-200 px-2 py-1 text-slate-800 hover:bg-slate-100">#{id}</button>)}
      </div>
      {evidence.evidenceIds.length < evidence.count && <p className="mt-1 text-xs text-slate-600">
        Showing {evidence.evidenceIds.length} of {evidence.count.toLocaleString()} supporting records.
      </p>}
    </div>
  );
}
