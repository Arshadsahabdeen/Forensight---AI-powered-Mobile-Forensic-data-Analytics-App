import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { expect, it, vi } from 'vitest';
import DashboardPage from '../features/dashboard/DashboardPage';
import type { DashboardData } from '../types/api';

vi.mock('../contexts/AuthContext', () => ({ usePermissions: () => ({ canWrite: true }) }));

it('opens the matching case overview when the user clicks the case title on its card', async () => {
  const queryClient = new QueryClient({ defaultOptions: { queries: { staleTime: Infinity } } });
  queryClient.setQueryData<DashboardData>(['dashboard'], {
    scope: 'ALL_CASES',
    generatedAt: '2026-12-02T00:00:00Z',
    cases: { total: 2, active: 1, openHighPriority: 0, byStatus: [{ label: 'OPEN', value: 1 }, { label: 'CLOSED', value: 1 }], byPriority: [] },
    evidence: {
      devices: 1, records: 20, files: 1, filesByIntegrity: { VERIFIED: 1, MISMATCH: 0, MISSING: 0, NOT_VERIFIED: 0 },
      recordsByType: [
        { label: 'SMS', value: 8 }, { label: 'CALL', value: 5 }, { label: 'LOCATION', value: 3 },
        { label: 'CONTACT', value: 2 }, { label: 'FILE', value: 1 }, { label: 'EMAIL', value: 1 }
      ]
    },
    processing: { queued: 0, running: 0, failed: 0, recentJobs: [] },
    review: { findingsNeedingReview: 0, reportsTotal: 0, reportsAwaitingReview: 0 },
    recentCases: [{ id: 42, caseNumber: 'FS-042', title: 'Synthetic device review', status: 'OPEN', priority: 'MEDIUM', leadInvestigator: 'Test Investigator', updatedAt: '2026-12-02T00:00:00Z' }],
    ongoingCases: [{ id: 42, caseNumber: 'FS-042', title: 'Synthetic device review', status: 'OPEN', priority: 'MEDIUM', leadInvestigator: 'Test Investigator', updatedAt: '2026-12-02T00:00:00Z' }],
    closedCases: [{ id: 43, caseNumber: 'FS-043', title: 'Completed evidence review', status: 'CLOSED', priority: 'LOW', leadInvestigator: 'Second Investigator', updatedAt: '2026-12-01T00:00:00Z' }],
    recentActivities: []
  });

  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <Routes>
          <Route path="/" element={<DashboardPage />} />
          <Route path="/cases/42" element={<h1>Case FS-042 overview</h1>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>
  );
  expect(screen.getByRole('heading', { name: 'Ongoing cases' })).toBeInTheDocument();
  expect(screen.getByRole('heading', { name: 'Recently closed' })).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Cases by status' })).toHaveTextContent('1Open1Closed');
  expect(screen.getByRole('region', { name: 'Evidence by type' })).toHaveTextContent('Other types2');
  expect(screen.getByRole('link', { name: 'Open evidence search' })).toHaveAttribute('href', '/evidence');
  expect(screen.getByRole('link', { name: /completed evidence review.*second investigator/i })).toHaveAttribute('href', '/cases/43');
  expect(screen.queryByRole('link', { name: 'New case' })).not.toBeInTheDocument();
  await userEvent.click(screen.getByRole('link', { name: /synthetic device review/i }));
  expect(screen.getByRole('heading', { name: 'Case FS-042 overview' })).toBeInTheDocument();
});
