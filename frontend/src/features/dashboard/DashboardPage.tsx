import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ArrowUpRight, ClipboardList, Database, FileCheck2, FolderCheck, FolderOpen } from 'lucide-react';
import { getDashboard } from '../../services/forensics';
import { friendlyError } from '../../services/errors';
import { usePermissions } from '../../contexts/AuthContext';
import { PageHeader } from '../../components/ui/PageHeader';
import { Card } from '../../components/ui/Card';
import { LinkButton } from '../../components/ui/Button';
import { StatusBadge } from '../../components/ui/Badge';
import { EmptyState, ErrorState, Skeleton } from '../../components/ui/Feedback';
import { formatRelative, humanize } from '../../lib/format';
import type { DashboardData, Metric } from '../../types/api';

const caseGrid = 'grid gap-3 sm:grid-cols-2';
const activityActions = new Set([
  'CASE_CREATED', 'CASE_UPDATED', 'EVIDENCE_IMPORTED', 'EVIDENCE_CUSTODY_TRANSFER',
  'FINDING_SUBMITTED', 'FINDING_REVIEWED', 'REPORT_GENERATED', 'REPORT_REVIEWED'
]);

function CaseCard({ item }: { item: DashboardData['recentCases'][number] }) {
  return (
    <Link to={`/cases/${item.id}`}
      className="surface-card case-card group flex h-full flex-col p-4 sm:p-5">
      <div className="flex items-start justify-between gap-3">
        <p className="mono rounded-md bg-slate-100 px-2 py-1 font-medium text-slate-700">{item.caseNumber}</p>
        <span className="case-card-arrow grid h-8 w-8 shrink-0 place-items-center rounded-full bg-slate-100 text-slate-700">
          <ArrowUpRight className="h-4 w-4" aria-hidden />
        </span>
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
    <section aria-labelledby="dashboard-attention" className="surface-card p-4 sm:p-5">
      <h2 id="dashboard-attention" className="text-sm font-semibold text-slate-950">Needs attention</h2>
      <ul className="mt-2 flex flex-wrap gap-x-5 gap-y-2 text-sm text-slate-700">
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
    { label: 'Ongoing cases', value: data.cases.active + onHold, detail: `${data.cases.active} open or active · ${onHold} on hold`, icon: FolderOpen },
    { label: 'Closed cases', value: closed, detail: `${data.cases.total} total cases`, icon: FolderCheck },
    { label: 'Evidence records', value: data.evidence.records, detail: `${data.evidence.devices} devices · ${data.evidence.files} source files`, icon: Database },
    { label: 'Findings and reports', value: data.review.findingsNeedingReview + data.review.reportsAwaitingReview, detail: 'Awaiting review', icon: FileCheck2 }
  ];

  return (
    <dl aria-label="Investigation summary" className="dashboard-metrics grid gap-3 min-[360px]:grid-cols-2">
      {metrics.map(({ label, value, detail, icon: Icon }, index) => (
        <div key={label} className={`surface-card dashboard-metric min-w-0 p-3.5 sm:p-4 ${index === 0 ? 'dashboard-metric-accent' : ''}`}>
          <dt className="flex justify-between gap-2 text-sm font-medium">
            {label}<Icon aria-hidden className="h-4 w-4 shrink-0" />
          </dt>
          <dd className="mt-3 text-3xl font-semibold leading-none tracking-tight tabular-nums">{value.toLocaleString()}</dd>
          <dd className="mt-1.5 text-xs leading-relaxed">{detail}</dd>
        </div>
      ))}
    </dl>
  );
}

function WorkloadCharts({ data }: { data: DashboardData }) {
  const statuses = data.cases.byStatus;
  const peak = Math.max(1, ...statuses.map(({ value }) => value));
  const categories: Metric[] = [...data.evidence.recordsByType]
    .filter(({ value }) => value > 0)
    .sort((a, b) => b.value - a.value);
  const evidence = categories.slice(0, 4);
  if (categories.length > 4) {
    evidence.push({ label: 'Other types', value: categories.slice(4).reduce((total, item) => total + item.value, 0) });
  }

  return (
    <>
      <section className="surface-card p-4 sm:p-5" aria-labelledby="case-workload">
        <h2 id="case-workload" className="font-semibold text-slate-950">Cases by status</h2>
        <p className="mt-1 text-xs text-slate-600">{data.cases.total.toLocaleString()} cases in your view</p>
        {statuses.length > 0 ? (
          <ul className="status-chart mt-4 flex justify-around gap-1">
            {statuses.map(({ label, value }) => (
              <li key={label} className="flex min-w-0 flex-1 flex-col items-center">
                <div className="flex h-24 w-full flex-col items-center justify-end gap-1">
                  <span className="text-xs font-semibold tabular-nums">{value.toLocaleString()}</span>
                  <div aria-hidden className="status-chart-bar" data-highlight={label === 'ACTIVE'}
                    style={{ height: `${value / peak * 78}%` }} />
                </div>
                <span className="mt-2 text-center text-xs leading-tight text-slate-600">{humanize(label)}</span>
              </li>
            ))}
          </ul>
        ) : <p className="mt-5 text-sm text-slate-600">No status breakdown available.</p>}
      </section>
      <section className="surface-card p-4 sm:p-5" aria-labelledby="evidence-breakdown">
        <div className="flex items-start justify-between gap-2">
          <h2 id="evidence-breakdown" className="font-semibold text-slate-950">Evidence by type</h2>
          <Link to="/evidence" aria-label="Open evidence search" className="case-card-arrow grid h-7 w-7 shrink-0 place-items-center rounded-full bg-slate-100 text-slate-700">
            <ArrowUpRight className="h-4 w-4" aria-hidden />
          </Link>
        </div>
        {evidence.length > 0 ? (
          <ul className="mt-2 space-y-2.5">
            {evidence.map(({ label, value }) => (
              <li key={label}>
                <div className="flex justify-between gap-2 text-xs text-slate-700">
                  <span>{humanize(label)}</span><span className="font-semibold tabular-nums">{value.toLocaleString()}</span>
                </div>
                <div className="evidence-chart-track mt-1" aria-hidden>
                  <div className="evidence-chart-bar" style={{ width: `${Math.min(100, value / Math.max(1, data.evidence.records) * 100)}%` }} />
                </div>
              </li>
            ))}
          </ul>
        ) : <p className="mt-5 text-sm text-slate-600">No evidence breakdown available.</p>}
      </section>
    </>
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
          <div className="dashboard-overview grid gap-3 sm:grid-cols-2 xl:grid-cols-[1.6fr_1fr_1fr]">
            <div className="sm:col-span-2 xl:col-span-1"><DashboardSummary data={data} /></div>
            <WorkloadCharts data={data} />
          </div>
          {(data.evidence.locationRecords != null || data.evidence.communicationRecords != null) && <nav aria-label="Investigation analytics" className="flex flex-wrap gap-2 text-xs">
            {data.evidence.locationRecords != null && <Link className="analytics-link" to="/geospatial">{data.evidence.locationRecords.toLocaleString()} location records <ArrowUpRight className="h-3.5 w-3.5" aria-hidden /></Link>}
            {data.evidence.communicationRecords != null && <Link className="analytics-link" to="/communications">{data.evidence.communicationRecords.toLocaleString()} communication records <ArrowUpRight className="h-3.5 w-3.5" aria-hidden /></Link>}
          </nav>}
          <Attention data={data} />
          <div className="grid items-start gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
            <section aria-labelledby="ongoing-cases-heading">
              <h2 id="ongoing-cases-heading" className="text-lg font-semibold tracking-tight text-slate-950">Ongoing cases</h2>
              <p className="mb-3 mt-0.5 text-sm text-slate-600">Latest updates across open, active, and on-hold investigations.</p>
              {data.ongoingCases.length ? (
                <ul className={`record-scroll ${caseGrid}`} tabIndex={0} aria-labelledby="ongoing-cases-heading">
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
                <ul className="record-scroll grid gap-3 sm:grid-cols-2 xl:grid-cols-1" tabIndex={0} aria-labelledby="closed-cases-heading">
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
            <section aria-labelledby="dashboard-activity" className="surface-card p-4 sm:p-5">
              <h2 id="dashboard-activity" className="text-base font-semibold text-slate-950">Recent case activity</h2>
              <ul className="record-scroll mt-2 divide-y divide-slate-100" tabIndex={0} aria-labelledby="dashboard-activity">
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
