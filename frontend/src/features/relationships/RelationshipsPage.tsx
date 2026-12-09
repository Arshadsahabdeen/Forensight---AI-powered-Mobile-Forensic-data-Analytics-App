import { GitBranch } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { PageHeader } from '../../components/ui/PageHeader';
import { Card } from '../../components/ui/Card';
import { EmptyState, Skeleton } from '../../components/ui/Feedback';
import { CasePicker } from '../../components/common/CasePicker';
import { useSelectedCase } from '../timeline/TimelinePage';
import { RelationshipExplorer } from './RelationshipExplorer';
import { WorkflowLinks } from '../investigation/common';

export default function RelationshipsPage() {
  const { caseId, detail, select, search } = useSelectedCase();
  const [params, setParams] = useSearchParams();
  const requested = Number(params.get('compareCaseId'));
  const comparison = Number.isSafeInteger(requested) && requested > 0 && requested !== caseId ? requested : undefined;
  return (
    <>
      <PageHeader title="Relationship explorer" description="People, identifiers, locations and devices connected by explainable rules, each backed by evidence records."
        actions={<CasePicker value={caseId} onChange={select} className="w-72" />} />
      {!caseId && <Card><EmptyState icon={<GitBranch className="h-6 w-6" />} title="Select a case" description="Choose a case to explore its relationships." /></Card>}
      {caseId && detail.isLoading && <Skeleton className="h-96" />}
      {caseId && detail.data && <div className="space-y-4">
        <WorkflowLinks caseId={caseId} links={[
          { to: '/geospatial', label: 'Compare device locations' }, { to: '/communications', label: 'Analyze communication relationships' }
        ]} />
        <RelationshipExplorer initialSearch={search} key={caseId} caseId={caseId} devices={detail.data.devices}
          compareCaseId={comparison} onCompareCase={(next) => setParams((current) => {
            const updated = new URLSearchParams(current);
            if (next === undefined) updated.delete('compareCaseId');
            else updated.set('compareCaseId', String(next));
            return updated;
          }, { replace: true })} />
      </div>}
      {caseId && detail.isError && <Card><EmptyState title="This case is not available" description="It may not exist or you may not have access." /></Card>}
    </>
  );
}
