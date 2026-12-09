import { RefreshCw } from 'lucide-react';
import { Link } from 'react-router-dom';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader } from '../../components/ui/Card';
import { Disclosure } from '../../components/ui/Disclosure';
import { Alert, ErrorState, Skeleton } from '../../components/ui/Feedback';
import { formatUtc } from '../../lib/format';
import { NarrativeSummary } from '../investigation/NarrativeSummary';
import type { CaseAnalysis, InvestigationNarrative } from '../../types/api';

export function AnalysisOverview({ analysis, error, isFetching, onRefresh, narrative, onOpenEvidence }: {
  analysis: CaseAnalysis | undefined;
  error: string | undefined;
  isFetching: boolean;
  onRefresh: () => void;
  narrative?: InvestigationNarrative;
  onOpenEvidence: (id: number) => void;
}) {
  return (
    <Card>
      <CardHeader title="Case analysis" description={analysis && `${analysis.caseNumber} · ${analysis.caseTitle}`}
        actions={analysis && <Button size="sm" variant="secondary" loading={isFetching} onClick={onRefresh}
          icon={<RefreshCw className="h-4 w-4" aria-hidden />}>Refresh analysis</Button>} />
      {!analysis && !isFetching && error && <ErrorState message={error} onRetry={onRefresh} />}
      {!analysis && (isFetching || !error) && (
        <CardBody className="space-y-2">
          <p role="status" className="text-sm text-slate-600">Analyzing case evidence…</p>
          <Skeleton className="h-5 w-2/3" />
        </CardBody>
      )}
      {analysis && (
        <CardBody className="space-y-3">
          {error && <Alert tone="warning" title="Could not refresh case analysis">{error}</Alert>}
          <p className="whitespace-pre-wrap break-words text-sm leading-relaxed text-slate-800">{analysis.summary}</p>
          <NarrativeSummary narrative={narrative} onOpenEvidence={onOpenEvidence} />
          <dl className="flex flex-wrap gap-x-5 gap-y-1 text-sm text-slate-600">
            <AnalysisCount label="Evidence records" count={analysis.evidenceCount} />
            <AnalysisCount label="Devices" count={analysis.deviceCount} />
            <AnalysisCount label="Source files" count={analysis.fileCount} />
          </dl>
          <p className="text-xs text-slate-500">Updated <time dateTime={analysis.generatedAt}>{formatUtc(analysis.generatedAt)}</time>
            {analysis.limitations.length > 0 && ` · ${analysis.limitations.length} evidence ${analysis.limitations.length === 1 ? 'limitation' : 'limitations'} below`}
          </p>
        </CardBody>
      )}
    </Card>
  );
}

function AnalysisCount({ label, count }: { label: string; count: number }) {
  return (
    <div className="flex gap-1.5">
      <dt>{label}</dt>
      <dd className="font-semibold tabular-nums text-slate-900">{count.toLocaleString()}</dd>
    </div>
  );
}

export function AnalysisSections({ analysis, onOpenEvidence }: { analysis: CaseAnalysis; onOpenEvidence: (id: number) => void }) {
  return (
    <Card>
      <CardHeader title="Investigation details" description="Expand a section to inspect its evidence and limitations." />
      <div className="divide-y divide-slate-100">
      {analysis.sections.map((section) => (
        <Disclosure key={section.id} title={section.title} hint={section.items.length ? String(section.items.length) : undefined}>
          <div className="flex flex-wrap items-center justify-between gap-2 px-4 pt-3 text-xs text-slate-600 sm:px-5">
            <p>{section.description}</p>
            {section.id === 'locations' ? <Link className="link" to={`/geospatial?caseId=${analysis.caseId}`}>Open map</Link>
              : section.id === 'timing' ? <Link className="link text-sm" to={`/timeline?caseId=${analysis.caseId}`}>Open timeline</Link>
              : undefined}
          </div>
          {section.items.length === 0 ? <CardBody><p className="text-sm text-slate-500">
            {section.id === 'related-cases' ? 'No exact identifier links appeared in the inspected comparison records.'
              : 'No corresponding observations were found in this case.'}
          </p></CardBody> : (
            <ul className="record-scroll divide-y divide-slate-100" tabIndex={0} aria-label={section.title}>
              {section.items.map((item, index) => (
                <li key={index} className="space-y-1.5 px-4 py-3 sm:px-5">
                  <h3 className="break-words text-sm font-semibold text-slate-900">{item.title}</h3>
                  <p className="whitespace-pre-wrap break-words text-sm leading-relaxed text-slate-700">{item.detail}</p>
                  {(item.evidenceIds.length > 0 || item.relatedCaseId != null) && (
                    <div className="flex flex-wrap items-center gap-2">
                      {item.evidenceIds.map((id) => (
                        <button key={id} type="button" aria-label={`Open evidence ${id}`} onClick={() => onOpenEvidence(id)}
                          className="mono rounded border border-slate-200 px-2 py-1 text-xs text-brand-700 hover:bg-brand-50">#{id}</button>
                      ))}
                      {item.relatedCaseId != null && (
                        <Link to={`/cases/${item.relatedCaseId}?tab=assistant`} aria-label={`Open related case ${item.title}`}
                          className="link text-sm">Open related case</Link>
                      )}
                    </div>
                  )}
                </li>
              ))}
            </ul>
          )}
        </Disclosure>
      ))}
      {analysis.limitations.length > 0 && (
        <Disclosure title="Evidence limitations" hint={String(analysis.limitations.length)}>
          <CardBody>
            <ul className="list-disc space-y-1 pl-4 text-sm text-slate-700">
              {analysis.limitations.map((item) => <li key={item}>{item}</li>)}
            </ul>
          </CardBody>
        </Disclosure>
      )}
      </div>
    </Card>
  );
}
