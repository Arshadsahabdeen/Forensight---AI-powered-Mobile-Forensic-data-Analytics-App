import { useQuery } from '@tanstack/react-query';
import { useSearchParams } from 'react-router-dom';
import { ArrowUpRight, RefreshCw } from 'lucide-react';
import { Button, LinkButton } from '../../components/ui/Button';
import { Card, CardBody, CardHeader } from '../../components/ui/Card';
import { discoverRelatedCases } from '../../services/forensics';
import { InvestigationPage, QueryBody, WorkflowLinks, type Scope } from '../investigation/common';
import { RelationshipExplorer } from './RelationshipExplorer';

export default function RelationshipsPage() {
  return (
    <InvestigationPage title="Relationships" description="Discover related cases and trace each connection to its source evidence." autoSelectFirst>
      {(scope) => <RelationshipWorkspace key={scope.caseId} {...scope} />}
    </InvestigationPage>
  );
}

function RelationshipWorkspace({ caseId, devices, initialSearch }: Scope) {
  const [params, setParams] = useSearchParams();
  const requested = Number(params.get('compareCaseId'));
  const comparison = Number.isSafeInteger(requested) && requested > 0 && requested !== caseId ? requested : undefined;
  const discovery = useQuery({
    queryKey: ['correlations', caseId, 'related-cases'],
    queryFn: ({ signal }) => discoverRelatedCases(caseId, signal),
    staleTime: 60_000
  });
  const comparisonUrl = (id: number) => {
    const next = new URLSearchParams(params);
    next.set('caseId', String(caseId));
    next.set('compareCaseId', String(id));
    return '?' + next.toString();
  };

  return <div className="space-y-4">
    <Card>
      <CardHeader title="Related cases" description="Automatically scans the other cases you can view."
        actions={<Button size="sm" variant="secondary" disabled={discovery.isFetching} onClick={() => void discovery.refetch()}
          icon={<RefreshCw className="h-4 w-4" aria-hidden />}>Scan again</Button>} />
      {discovery.isFetching && <p role="status" className="px-4 py-3 text-sm text-slate-600 sm:px-5">Scanning case evidence…</p>}
      {(!discovery.isFetching || discovery.data) && <QueryBody query={discovery}>{(data) => <>
        {data.relatedCases.length === 0 ? <CardBody>
          <p className="text-sm text-slate-800">{data.accessibleCases === 0 ? 'No other accessible cases to compare.'
            : data.limited ? 'No matches found in the cases scanned.' : 'No related cases found in the available evidence.'}</p>
        </CardBody> : <ul aria-label="Automatically discovered cases" tabIndex={0} className="record-scroll divide-y divide-slate-100">
          {data.relatedCases.map(({ investigation, totalSignals, exactSignals, signalLabels }) => (
            <li key={investigation.id} className="flex flex-wrap items-center justify-between gap-2 px-4 py-3 sm:px-5">
              <div className="min-w-0">
                <p className="break-words text-sm font-semibold text-slate-950">{investigation.title}</p>
                <p className="mt-0.5 break-words text-xs text-slate-600">
                  {investigation.caseNumber} · {exactSignals} exact · {totalSignals - exactSignals} inferred
                </p>
                {signalLabels.length > 0 && <p className="mt-1 [overflow-wrap:anywhere] text-xs text-slate-700">{signalLabels.join(' · ')}</p>}
              </div>
              <LinkButton to={comparisonUrl(investigation.id)} replace size="sm" variant="secondary"
                aria-label={`Compare with ${investigation.title}`} icon={<ArrowUpRight className="h-3.5 w-3.5" aria-hidden />}>Compare</LinkButton>
            </li>
          ))}
        </ul>}
        {data.accessibleCases > 0 && <p className="border-t border-slate-100 px-4 py-2.5 text-xs text-slate-600 sm:px-5">
          Scanned {data.casesScanned} of {data.accessibleCases} accessible cases.
          {data.limited && ' The scan reached its evidence or case limit. Unscanned cases were not assessed.'}
        </p>}
      </>}</QueryBody>}
    </Card>
    <RelationshipExplorer initialSearch={initialSearch} caseId={caseId} devices={devices} compareCaseId={comparison}
      onCompareCase={(next) => setParams((current) => {
        const updated = new URLSearchParams(current);
        updated.set('caseId', String(caseId));
        if (next === undefined) updated.delete('compareCaseId');
        else updated.set('compareCaseId', String(next));
        return updated;
      }, { replace: true })} />
    <WorkflowLinks caseId={caseId} links={[
      { to: '/geospatial', label: 'Compare device locations' }, { to: '/communications', label: 'Analyze communication relationships' }
    ]} />
  </div>;
}
