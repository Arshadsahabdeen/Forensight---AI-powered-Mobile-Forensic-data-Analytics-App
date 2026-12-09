import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { api } from '../services/api';
import type { Role } from '../types/auth';
import type { CaseRelationshipComparison, TimelineEvent } from '../types/api';
import { TimelineHighlights } from '../features/timeline/TimelineHighlights';
import { ComparisonSummary } from '../features/relationships/ComparisonSummary';

const authState = {
  user: null as null | { id: number; username: string; fullName: string; email: string; roles: Role[]; updatedAt: string },
  isLoading: false,
  isAuthenticated: false,
  login: vi.fn(),
  logout: vi.fn()
};

vi.mock('../contexts/AuthContext', () => ({
  useAuth: () => ({ ...authState, hasRole: (roles: string[]) => Boolean(authState.user?.roles.some((r) => roles.includes(r))) }),
  usePermissions: () => ({ isAdmin: authState.user?.roles.includes('ADMIN') ?? false, canWrite: true, canReview: false })
}));

import { ProtectedRoute, RoleProtectedRoute } from '../routes/ProtectedRoute';
import { Sidebar } from '../components/layout/Sidebar';
import { LoginPage } from '../features/authentication/LoginPage';

function signIn(role: Role) {
  authState.user = { id: 1, username: role.toLowerCase(), fullName: `${role} User`, email: 'x@y.z', roles: [role], updatedAt: '' };
  authState.isAuthenticated = true;
}

beforeEach(() => {
  authState.user = null;
  authState.isAuthenticated = false;
  authState.login.mockReset();
});

it('shows highlight dates in the selected timezone and opens the source evidence', async () => {
  const user = userEvent.setup();
  const openEvidence = vi.fn();
  const event: TimelineEvent = {
    evidenceId: 47, artifactType: 'PHOTO', category: 'MEDIA', title: 'Annex exhibit',
    summary: null, source: null, target: null, phoneNumber: null, contactName: null,
    location: null, latitude: null, longitude: null, eventTime: '2026-11-22T20:30:00Z',
    originalTimestamp: null, originalTimezone: null, timestampStatus: 'EXACT', deviceId: 1,
    deviceName: 'Seized handset', caseId: 1, sourceFileId: null, sourceRecordRef: null, flags: []
  };
  render(<TimelineHighlights highlights={[{ reason: 'MEDIA', event }]} onOpen={openEvidence} />);

  expect(screen.getByText('23 Nov 2026')).toBeInTheDocument();
  expect(screen.getByText('02:00:00 IST')).toBeInTheDocument();
  await user.selectOptions(screen.getByRole('combobox', { name: 'Time zone' }), 'UTC');
  expect(screen.getByText('22 Nov 2026')).toBeInTheDocument();
  expect(screen.getByText('20:30:00 UTC')).toBeInTheDocument();
  await user.click(screen.getByRole('button', { name: /annex exhibit/i }));
  expect(openEvidence).toHaveBeenCalledWith(47);
});

it('opens supporting records from both cases and reports an empty comparison', async () => {
  const user = userEvent.setup();
  const openEvidence = vi.fn();
  const comparison: CaseRelationshipComparison = {
    first: { id: 4, caseNumber: 'CBD-26-041', title: 'Ganapathy Handset Recovery' },
    second: { id: 3, caseNumber: 'CBN-26-033', title: 'Singanallur Narcotics Network Inquiry' },
    firstRecords: 160, secondRecords: 190, exactSignals: 1, totalSignals: 1,
    signals: [{
      type: 'EXACT_IDENTIFIER', basis: 'VERIFIED_RECORD', label: '+12025550130',
      explanation: 'The same identifier is recorded in both cases.',
      firstEvidence: { count: 1, evidenceIds: [801] }, secondEvidence: { count: 2, evidenceIds: [601, 602] }
    }]
  };
  const toggleGraph = vi.fn();
  const client = new QueryClient();
  const view = render(<QueryClientProvider client={client}><MemoryRouter>
    <ComparisonSummary comparison={comparison} onOpenEvidence={openEvidence} showFullGraph={false} onToggleGraph={toggleGraph} />
  </MemoryRouter></QueryClientProvider>);
  expect(screen.getByRole('group', { name: 'Cross-case connection map' })).toHaveTextContent('+12025550130');
  await user.click(screen.getByRole('button', { name: 'Open evidence 801 from CBD-26-041' }));
  await user.click(screen.getByRole('button', { name: 'Open evidence 601 from CBN-26-033' }));
  expect(openEvidence.mock.calls).toEqual([[801], [601]]);
  const request = vi.spyOn(api, 'get').mockImplementation(async (url) => ({
    data: url === '/cases/4/correlations/narrative' ? { status: 'LOCAL', points: [] } :
      { evidence: { id: Number(url?.split('/').pop()), contactName: 'Test contact' } }
  }));
  try {
    expect(request).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Summarize' }));
    const summary = screen.getByRole('region', { name: 'Comparison findings' });
    expect(summary).toHaveTextContent('The same identifier is recorded in both cases.');
    expect(await screen.findByText('Recorded subjects: Test contact')).toBeVisible();
    expect(request).toHaveBeenCalledWith('/cases/4/correlations/narrative', expect.anything());
    await user.click(screen.getByRole('button', { name: 'Hide summary' }));
    expect(summary).not.toBeInTheDocument();
  } finally {
    request.mockRestore();
  }
  await user.click(screen.getByRole('button', { name: 'View full graph' }));
  expect(toggleGraph).toHaveBeenCalledOnce();
  view.rerender(<QueryClientProvider client={client}><MemoryRouter>
    <ComparisonSummary comparison={{ ...comparison, totalSignals: 0, exactSignals: 0, signals: [] }}
      onOpenEvidence={openEvidence} showFullGraph={false} onToggleGraph={toggleGraph} />
  </MemoryRouter></QueryClientProvider>);
  expect(screen.getByText(/no exact identifiers/i)).toBeInTheDocument();
});

function renderRoutes(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/login" element={<p>login page</p>} />
        <Route path="/unauthorized" element={<p>unauthorized page</p>} />
        <Route element={<ProtectedRoute />}>
          <Route path="/cases" element={<p>cases page</p>} />
          <Route element={<RoleProtectedRoute roles={['ADMIN']} />}>
            <Route path="/audit" element={<p>audit page</p>} />
          </Route>
        </Route>
      </Routes>
    </MemoryRouter>
  );
}

describe('route guards', () => {
  it('sends anonymous users to the sign-in page', () => {
    renderRoutes('/cases');
    expect(screen.getByText('login page')).toBeInTheDocument();
  });

  it('blocks non-administrators from admin pages', () => {
    signIn('REVIEWER');
    renderRoutes('/audit');
    expect(screen.getByText('unauthorized page')).toBeInTheDocument();
  });

  it('lets administrators through', () => {
    signIn('ADMIN');
    renderRoutes('/audit');
    expect(screen.getByText('audit page')).toBeInTheDocument();
  });
});

describe('navigation', () => {
  it('shows administration links only to administrators', () => {
    signIn('INVESTIGATOR');
    const { unmount } = render(<MemoryRouter><Sidebar open={false} onClose={() => undefined} /></MemoryRouter>);
    expect(screen.getAllByRole('link', { name: 'Cases' }).length).toBeGreaterThan(0);
    expect(screen.queryByRole('link', { name: 'Audit log' })).not.toBeInTheDocument();
    unmount();

    signIn('ADMIN');
    render(<MemoryRouter><Sidebar open={false} onClose={() => undefined} /></MemoryRouter>);
    expect(screen.getByRole('link', { name: 'Audit log' })).toHaveAttribute('href', '/audit');
  });
});

describe('sign-in form', () => {
  it('validates required fields before calling the API', async () => {
    const user = userEvent.setup();
    render(<MemoryRouter><LoginPage /></MemoryRouter>);
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(screen.getByText('Enter your username or email.')).toBeInTheDocument();
    expect(screen.getByText('Enter your password.')).toBeInTheDocument();
    expect(authState.login).not.toHaveBeenCalled();
  });

  it('submits trimmed credentials and shows server errors', async () => {
    const user = userEvent.setup();
    authState.login.mockRejectedValueOnce(new Error('Invalid username or password'));
    render(<MemoryRouter><LoginPage /></MemoryRouter>);
    await user.type(screen.getByLabelText('Username or email'), '  admin ');
    await user.type(screen.getByLabelText('Password'), 'secret');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(authState.login).toHaveBeenCalledWith('admin', 'secret');
    expect(await screen.findByText('Invalid username or password')).toBeInTheDocument();
  });

  it('explains why a session ended', () => {
    window.sessionStorage.setItem('forensight_session_notice', 'You were signed out after 30 minutes of inactivity.');
    render(<MemoryRouter><LoginPage /></MemoryRouter>);
    expect(screen.getByText('You were signed out after 30 minutes of inactivity.')).toBeInTheDocument();
  });
});
