import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ArrowUpRight, ClipboardList } from 'lucide-react';
import { getDashboard } from '../../services/forensics';
import { friendlyError } from '../../services/errors';
import { usePermissions } from '../../contexts/AuthContext';
import { PageHeader } from '../../components/ui/PageHeader';
import { Card } from '../../components/ui/Card';
import { LinkButton } from '../../components/ui/Button';
import { StatusBadge } from '../../components/ui/Badge';
import { EmptyState, ErrorState, Skeleton } from '../../components/ui/Feedback';
import { formatRelative, humanize } from '../../lib/format';
import type { DashboardData } from '../../types/api';

const caseGrid = 'grid gap-3 sm:grid-cols-2';
const activityActions = new Set([
  'CASE_CREATED', 'CASE_UPDATED', 'EVIDENCE_IMPORTED', 'EVIDENCE_CUSTODY_TRANSFER',
  'FINDING_SUBMITTED', 'FINDING_REVIEWED', 'REPORT_GENERATED', 'REPORT_REVIEWED'
]);

function CaseCard({ item }: { item: DashboardData['recentCases'][number] }) {
  return (
    <Link to={`/cases/${item.id}`}
      className="group flex h-full flex-col rounded-xl border border-slate-200 bg-white p-4 transition-colors hover:border-slate-400 hover:bg-slate-50 sm:p-5">
      <div className="flex items-start justify-between gap-3">
        <p className="text-xs font-medium text-slate-600">{item.caseNumber}</p>
        <ArrowUpRight className="h-4 w-4 shrink-0 text-slate-500 group-hover:text-slate-950" aria-hidden />
      </div>
      <h3 className="mb-3 mt-1.5 break-words text-base font-semibold leading-snug text-slate-950">{item.title}</h3>
      <div className="mt-auto flex flex-wrap gap-1.5">
        <StatusBadge value={item.status} />
        <StatusBadge value={item.priority} />
      </div>
      <div className="mt-4 flex flex-wrap justify-between gap-x-3 gap-y-1 border-t border-slate-100 pt-3 text-xs text-slate-600">
        <span className="min-w-0 break-words">Lead: {item.leadInvestigator || 'Unassigned'}</span>
        <time dateTime={item.updatedAt}>Updated {formatRelative(item.updatedAt)}</time>
      </div>
    </Link>
  );
}

function Attention({ data }: { data: DashboardData }) {
  const integrityIssues = data.evidence.filesByIntegrity.MISMATCH + data.evidence.filesByIntegrity.MISSING;
  const { openHighPriority } = data.cases;
  const { failed, running, queued } = data.processing;
  const { findingsNeedingReview, reportsAwaitingReview } = data.review;
  if (!integrityIssues && !openHighPriority && !failed && !running && !queued && !findingsNeedingReview && !reportsAwaitingReview) return null;

  return (
    <section aria-labelledby="dashboard-attention" className="rounded-xl border border-slate-200 bg-white p-4 sm:p-5">
      <h2 id="dashboard-attention" className="text-sm font-semibold text-slate-950">Needs attention</h2>
      <ul className="mt-2 space-y-2 text-sm text-slate-700">
        {integrityIssues > 0 && <li className="text-red-800">Evidence integrity issues: {integrityIssues}</li>}
        {openHighPriority > 0 && <li>High or critical priority open cases: {openHighPriority}</li>}
        {(failed > 0 || running > 0 || queued > 0) && (
          <li>
            <Link to="/processing" className="link underline underline-offset-2">Processing monitor</Link>
            <span className="ml-2">
              {running} running {'·'} {queued} queued {'·'} <span className={failed > 0 ? 'text-red-800' : undefined}>{failed} failed</span>
            </span>
          </li>
        )}
        {findingsNeedingReview > 0 && <li>Findings awaiting review: {findingsNeedingReview}</li>}
        {reportsAwaitingReview > 0 && <li><Link to="/reports" className="link underline underline-offset-2">Reports awaiting review: {reportsAwaitingReview}</Link></li>}
      </ul>
    </section>
  );
}

function DashboardSummary({ data }: { data: DashboardData }) {
  const onHold = data.cases.byStatus.find((item) => item.label === 'ON_HOLD')?.value ?? 0;
  const closed = data.cases.byStatus.find((item) => item.label === 'CLOSED')?.value ?? 0;
  const metrics = [
    { label: 'Ongoing cases', value: data.cases.active + onHold, detail: `${data.cases.active} open or active · ${onHold} on hold` },
    { label: 'Closed cases', value: closed, detail: `${data.cases.total} total cases` },
    { label: 'Evidence records', value: data.evidence.records, detail: `${data.evidence.devices} devices · ${data.evidence.files} source files` },
    { label: 'Findings and reports', value: data.review.findingsNeedingReview + data.review.reportsAwaitingReview, detail: 'Awaiting review' }
  ];

  return (
    <dl aria-label="Investigation summary" className="grid gap-px overflow-hidden rounded-xl border border-slate-200 bg-slate-200 min-[360px]:grid-cols-2 xl:grid-cols-4">
      {metrics.map((item) => (
        <div key={item.label} className="min-w-0 bg-white p-4">
          <dt className="text-sm font-medium text-slate-700">{item.label}</dt>
          <dd className="mt-1 text-2xl font-semibold tabular-nums text-slate-950">{item.value.toLocaleString()}</dd>
          <dd className="mt-1 text-xs leading-relaxed text-slate-600">{item.detail}</dd>
        </div>
      ))}
    </dl>
  );
}

export default function DashboardPage() {
  const { canWrite } = usePermissions();
  const dashboard = useQuery({ queryKey: ['dashboard'], queryFn: getDashboard, refetchInterval: 30_000 });
  const data = dashboard.data;
  const activity = data?.recentActivities
    .filter((item) => item.caseId && item.success && activityActions.has(item.action))
    .slice(0, 4) ?? [];

  return (
    <>
      <PageHeader title="Dashboard"
        description={data?.scope === 'ASSIGNED_CASES' ? 'Overview of cases assigned to you.' : 'Investigation workload, case progress and evidence.'}
        actions={<LinkButton to="/cases" variant="secondary">All cases</LinkButton>} />

      {dashboard.isError && <Card><ErrorState message={friendlyError(dashboard.error)} onRetry={() => void dashboard.refetch()} /></Card>}
      {dashboard.isLoading && (
        <div className={caseGrid}>
          {Array.from({ length: 4 }).map((_, index) => <Skeleton key={index} className="h-32" />)}
        </div>
      )}

      {data && (
        <div className="space-y-5">
          <DashboardSummary data={data} />
          {(data.evidence.locationRecords != null || data.evidence.communicationRecords != null) && <nav aria-label="Investigation analytics" className="flex flex-wrap gap-x-5 gap-y-2 text-sm">
            {data.evidence.locationRecords != null && <Link className="link" to="/geospatial">{data.evidence.locationRecords.toLocaleString()} location records</Link>}
            {data.evidence.communicationRecords != null && <Link className="link" to="/communications">{data.evidence.communicationRecords.toLocaleString()} communication records</Link>}
          </nav>}
          <Attention data={data} />
          <div className="grid items-start gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
            <section aria-labelledby="ongoing-cases-heading">
              <h2 id="ongoing-cases-heading" className="text-lg font-semibold tracking-tight text-slate-950">Ongoing cases</h2>
              <p className="mb-3 mt-0.5 text-sm text-slate-600">Latest updates across open, active, and on-hold investigations.</p>
              {data.ongoingCases.length ? (
                <ul className={caseGrid}>
                  {data.ongoingCases.map((item) => (
                    <li key={item.id} className="min-w-0"><CaseCard item={item} /></li>
                  ))}
                </ul>
              ) : (
                <Card><EmptyState icon={<ClipboardList className="h-6 w-6" />} title="No ongoing cases"
                  description={canWrite ? 'Open Cases to start or manage an investigation.' : 'You have no ongoing cases in your scope.'} /></Card>
              )}
            </section>

            <section aria-labelledby="closed-cases-heading">
              <h2 id="closed-cases-heading" className="text-lg font-semibold tracking-tight text-slate-950">Recently closed</h2>
              <p className="mb-3 mt-0.5 text-sm text-slate-600">Closed cases, ordered by their last update.</p>
              {data.closedCases.length ? (
                <ul className="grid gap-3 sm:grid-cols-2 xl:grid-cols-1">
                  {data.closedCases.map((item) => (
                    <li key={item.id} className="min-w-0"><CaseCard item={item} /></li>
                  ))}
                </ul>
              ) : (
                <Card><EmptyState title="No closed cases in your scope" /></Card>
              )}
            </section>
          </div>

          {activity.length > 0 && (
            <section aria-labelledby="dashboard-activity" className="rounded-xl border border-slate-200 bg-white p-4 sm:p-5">
              <h2 id="dashboard-activity" className="text-base font-semibold text-slate-950">Recent case activity</h2>
              <ul className="mt-2 divide-y divide-slate-100">
                {activity.map((item) => (
                  <li key={item.id} className="flex flex-wrap justify-between gap-x-3 gap-y-1 py-2.5 text-sm">
                    <Link to={`/cases/${item.caseId}?tab=activity`} className="link min-w-0 break-words">
                      {item.description || humanize(item.action)}
                    </Link>
                    <span className="text-xs text-slate-600">{item.actor || 'System'} · {formatRelative(item.timestamp)}</span>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      )}
    </>
  );
}
