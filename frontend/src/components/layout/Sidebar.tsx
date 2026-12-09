import {
  Activity,
  Bot,
  ClipboardList,
  Database,
  FileText,
  GitBranch,
  HardDrive,
  History,
  LayoutDashboard,
  MapPin,
  MessagesSquare,
  Settings,
  ShieldCheck,
  Users,
  X
} from 'lucide-react';
import { useEffect } from 'react';
import { NavLink } from 'react-router-dom';
import { Logo } from '../common/Logo';
import { useAuth } from '../../contexts/AuthContext';
import type { Role } from '../../types/auth';

const ALL: Role[] = ['ADMIN', 'INVESTIGATOR', 'REVIEWER'];

const sections: { title: string; items: { label: string; path: string; icon: typeof LayoutDashboard; roles: Role[] }[] }[] = [
  { title: 'Overview', items: [{ label: 'Dashboard', path: '/dashboard', icon: LayoutDashboard, roles: ALL }] },
  {
    title: 'Investigation',
    items: [
      { label: 'Cases', path: '/cases', icon: ClipboardList, roles: ALL },
      { label: 'Devices', path: '/devices', icon: HardDrive, roles: ALL },
      { label: 'Evidence search', path: '/evidence', icon: Database, roles: ALL },
      { label: 'Timeline', path: '/timeline', icon: History, roles: ALL },
      { label: 'Relationships', path: '/relationships', icon: GitBranch, roles: ALL },
      { label: 'Geospatial Investigation', path: '/geospatial', icon: MapPin, roles: ALL },
      { label: 'Communication Intelligence', path: '/communications', icon: MessagesSquare, roles: ALL },
      { label: 'Assistant', path: '/assistant', icon: Bot, roles: ALL }
    ]
  },
  {
    title: 'Output',
    items: [
      { label: 'Reports', path: '/reports', icon: FileText, roles: ALL },
      { label: 'Processing', path: '/processing', icon: Activity, roles: ALL }
    ]
  },
  {
    title: 'Administration',
    items: [
      { label: 'Audit log', path: '/audit', icon: ShieldCheck, roles: ['ADMIN'] },
      { label: 'Users', path: '/users', icon: Users, roles: ['ADMIN'] },
      { label: 'Settings', path: '/settings', icon: Settings, roles: ['ADMIN'] }
    ]
  }
];

export function Sidebar({ open, onClose, collapsed = false }: { open: boolean; onClose: () => void; collapsed?: boolean }) {
  const { hasRole } = useAuth();
  useEffect(() => {
    if (!open) return;
    const close = (event: KeyboardEvent) => { if (event.key === 'Escape') onClose(); };
    window.addEventListener('keydown', close);
    return () => window.removeEventListener('keydown', close);
  }, [open, onClose]);
  const nav = (compact: boolean) => (
    <nav aria-label="Main" className="flex-1 space-y-4 overflow-x-hidden overflow-y-auto px-2.5 py-4">
      {sections.map((section) => {
        const items = section.items.filter((item) => hasRole(item.roles));
        if (items.length === 0) return null;
        return (
          <div key={section.title}>
            <p className={compact ? 'sr-only' : 'whitespace-nowrap px-2 pb-1 text-xs font-medium text-slate-600'}>{section.title}</p>
            <ul className="space-y-0.5">
              {items.map(({ label, path, icon: Icon }) => (
                <li key={path}>
                  <NavLink
                    to={path}
                    aria-label={label}
                    title={compact ? label : undefined}
                    onClick={onClose}
                    className={({ isActive }) =>
                      `workspace-nav-link flex items-center gap-2.5 rounded-lg px-2 py-1.5 text-sm ${
                        isActive ? 'bg-slate-950 font-semibold text-white' : 'text-slate-700 hover:bg-slate-100 hover:text-slate-950'
                      }`
                    }
                  >
                    <Icon className="h-4 w-4 shrink-0" aria-hidden />
                    <span className="workspace-nav-label min-w-0 break-words leading-snug" data-collapsed={compact}>{label}</span>
                  </NavLink>
                </li>
              ))}
            </ul>
          </div>
        );
      })}
    </nav>
  );

  return (
    <>
      <aside id="desktop-navigation" data-collapsed={collapsed} className={`workspace-sidebar no-print fixed bottom-4 left-3 top-[4.75rem] z-20 hidden flex-col lg:flex ${collapsed ? 'w-12' : 'w-[14.25rem]'}`}>
        {nav(collapsed)}
      </aside>
      {open && (
        <div className="fixed inset-0 z-40 lg:hidden" role="dialog" aria-modal="true" aria-label="Navigation">
          <div className="absolute inset-0 bg-slate-900/40" onClick={onClose} />
          <aside className="workspace-drawer-left absolute inset-y-0 left-0 flex w-64 flex-col bg-white shadow-overlay">
            <div className="flex h-14 items-center justify-between border-b border-slate-200 px-4">
              <Logo />
              <button type="button" aria-label="Close navigation" onClick={onClose} className="rounded p-1 text-slate-500 hover:bg-slate-100">
                <X className="h-5 w-5" />
              </button>
            </div>
            {nav(false)}
          </aside>
        </div>
      )}
    </>
  );
}
