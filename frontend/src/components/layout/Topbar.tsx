import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { Bell, LogOut, Menu, PanelLeft, Plus, Settings, Users } from 'lucide-react';
import { useAuth, usePermissions } from '../../contexts/AuthContext';
import { humanize, initials } from '../../lib/format';
import { getDashboard, getInvestigators, getSessionPolicy } from '../../services/forensics';
import { friendlyError } from '../../services/errors';
import { Logo } from '../common/Logo';
import { Button, IconButton, LinkButton, buttonClass } from '../ui/Button';
import { KeyValueList } from '../ui/Card';
import { Drawer } from '../ui/Dialog';
import { Alert } from '../ui/Feedback';
import { WorkspaceSearch } from './WorkspaceSearch';
import type { DashboardData } from '../../types/api';

type Panel = 'teams' | 'notifications' | 'settings' | 'profile';
type Notification = { label: string; count: number; to: string };

function notifications(data?: DashboardData): Notification[] {
  if (!data) return [];
  return [
    { label: 'Evidence files with integrity issues', count: data.evidence.filesByIntegrity.MISMATCH + data.evidence.filesByIntegrity.MISSING, to: '/cases' },
    { label: 'Failed imports', count: data.processing.failed, to: '/processing?status=FAILED' },
    { label: 'Imports queued or running', count: data.processing.queued + data.processing.running, to: '/processing' },
    { label: 'High or critical priority open cases', count: data.cases.openHighPriority, to: '/cases' },
    { label: 'Findings awaiting review', count: data.review.findingsNeedingReview, to: '/cases' },
    { label: 'Reports awaiting review', count: data.review.reportsAwaitingReview, to: '/reports' }
  ].filter((item) => item.count > 0);
}

export function Topbar({ onMenu, collapsed, onCollapse }: {
  onMenu: () => void;
  collapsed: boolean;
  onCollapse: () => void;
}) {
  const { user, logout } = useAuth();
  const { isAdmin, canWrite } = usePermissions();
  const [panel, setPanel] = useState<Panel | null>(null);
  const close = () => setPanel(null);
  const dashboard = useQuery({ queryKey: ['dashboard'], queryFn: getDashboard, staleTime: 30_000, refetchInterval: 60_000 });
  const directory = useQuery({ queryKey: ['investigators'], queryFn: getInvestigators, staleTime: 60_000, enabled: panel === 'teams' });
  const policy = useQuery({ queryKey: ['session-policy'], queryFn: getSessionPolicy, staleTime: 5 * 60_000, enabled: panel === 'settings' });
  const alerts = notifications(dashboard.data);

  return (
    <header className="workspace-topbar no-print sticky top-0 z-30 flex flex-wrap items-center gap-x-1 gap-y-2 px-2 py-2 sm:gap-x-3 sm:px-4 md:flex-nowrap lg:h-16 lg:px-5">
      <IconButton label="Open navigation" onClick={onMenu} className="!w-7 lg:hidden"><Menu className="h-4 w-4" aria-hidden /></IconButton>
      <IconButton label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'} aria-controls="desktop-navigation"
        aria-expanded={!collapsed} onClick={onCollapse} className="hidden lg:inline-flex"><PanelLeft className="h-4 w-4" aria-hidden /></IconButton>
      <Link to="/dashboard" aria-label="Forensight dashboard" className="shrink-0 pr-1 sm:pr-3">
        <Logo showTagline={false} />
      </Link>
      <WorkspaceSearch />
      <div aria-label="Workspace actions" className="workspace-topbar-actions ml-auto flex shrink-0 items-center gap-0.5 rounded-full p-1">
        <Button variant="ghost" size="sm" className="!w-7 !px-0 sm:!w-auto sm:!px-2" aria-label="My investigation teams"
          title="My investigation teams" aria-haspopup="dialog" onClick={() => setPanel('teams')}>
          <Users className="h-4 w-4" aria-hidden /><span className="hidden xl:inline">Investigation workspace</span>
        </Button>
        {canWrite && <Link to="/cases/new" aria-label="Quick create case" title="Quick create case"
          className={buttonClass('primary', 'sm', '!w-7 !px-0 sm:!w-auto sm:!px-2.5')}>
          <Plus className="h-4 w-4" aria-hidden /><span className="hidden xl:inline">Quick create</span>
        </Link>}
        <IconButton label={alerts.length ? `Notifications (${alerts.length} alert types)` : 'Notifications'} className="relative !w-7 sm:!w-9"
          aria-haspopup="dialog" onClick={() => setPanel('notifications')}>
          <Bell className="h-4 w-4" aria-hidden />
          {alerts.length > 0 && <span className="absolute right-1 top-1 h-1.5 w-1.5 rounded-full bg-slate-900 ring-2 ring-white" aria-hidden />}
        </IconButton>
        {isAdmin ? <Link to="/settings" aria-label="Settings" title="Settings" className={buttonClass('ghost', 'sm', '!w-7 !px-0 sm:!w-9')}>
          <Settings className="h-4 w-4" aria-hidden />
        </Link> : <IconButton label="Settings" className="!w-7 sm:!w-9" aria-haspopup="dialog" onClick={() => setPanel('settings')}>
          <Settings className="h-4 w-4" aria-hidden />
        </IconButton>}
        <IconButton label="My profile" aria-haspopup="dialog" onClick={() => setPanel('profile')} className="!w-7 sm:!w-9">
          <span className="grid h-7 w-7 place-items-center rounded-full bg-slate-200 text-xs font-semibold text-slate-800">{initials(user?.fullName)}</span>
        </IconButton>
      </div>

      <Drawer open={panel === 'teams'} onClose={close} title="My investigation teams" subtitle="Investigation workspace" narrow
        actions={isAdmin && <LinkButton to="/users" size="sm" variant="secondary" onClick={close}>Manage</LinkButton>}>
        <h3 className="mb-2 text-sm font-semibold">Investigator directory</h3>
        {directory.isLoading ? <p role="status" className="text-sm text-slate-600">Loading investigators…</p>
          : directory.isError ? <Alert tone="danger">{friendlyError(directory.error)}</Alert>
          : directory.data?.length ? (
            <ul className="divide-y divide-slate-100">
              {directory.data.map((person) => (
                <li key={person.username} className="py-3 text-sm">
                  <p className="break-words font-medium">{person.fullName}{person.username === user?.username ? ' (you)' : ''}</p>
                  <p className="break-words text-xs text-slate-600">@{person.username}</p>
                </li>
              ))}
            </ul>
          ) : <p className="text-sm text-slate-600">No active investigators in the directory.</p>}
      </Drawer>

      <Drawer open={panel === 'notifications'} onClose={close} title="Notifications" subtitle="Live alerts for the cases you can access" narrow>
        {dashboard.isLoading ? <p role="status" className="text-sm text-slate-600">Loading alerts…</p>
          : dashboard.isError ? <Alert tone="danger">{friendlyError(dashboard.error)}</Alert>
          : alerts.length ? (
            <ul className="divide-y divide-slate-100">
              {alerts.map((alert) => (
                <li key={alert.label}>
                  <Link to={alert.to} onClick={close} className="flex items-center justify-between gap-3 rounded-md px-2 py-3 text-sm hover:bg-slate-100">
                    <span>{alert.label}</span><span className="rounded bg-slate-100 px-2 py-0.5 font-semibold tabular-nums">{alert.count}</span>
                  </Link>
                </li>
              ))}
            </ul>
          ) : <p className="text-sm text-slate-600">No active investigation alerts.</p>}
      </Drawer>

      <Drawer open={panel === 'settings'} onClose={close} title="Settings" subtitle="Your workspace session policy" narrow>
        {policy.isLoading ? <p role="status" className="text-sm text-slate-600">Loading session policy…</p>
          : policy.isError ? <Alert tone="danger">{friendlyError(policy.error)}</Alert>
          : policy.data && <KeyValueList columns={1} items={[
            { label: 'Idle timeout', value: `${policy.data.sessionTimeoutMinutes} minutes` },
            { label: 'Default page size', value: policy.data.defaultPageSize },
            { label: 'Maintenance mode', value: policy.data.maintenanceMode ? 'On' : 'Off' }
          ]} />}
      </Drawer>

      <Drawer open={panel === 'profile'} onClose={close} title="My profile" narrow>
        <KeyValueList columns={1} items={[
          { label: 'Name', value: user?.fullName },
          { label: 'Username', value: user?.username },
          { label: 'Email', value: user?.email },
          { label: 'Roles', value: user?.roles.map(humanize).join(', ') }
        ]} />
        <Button variant="secondary" className="mt-6" icon={<LogOut className="h-4 w-4" aria-hidden />}
          onClick={() => { close(); void logout(); }}>Sign out</Button>
      </Drawer>
    </header>
  );
}
