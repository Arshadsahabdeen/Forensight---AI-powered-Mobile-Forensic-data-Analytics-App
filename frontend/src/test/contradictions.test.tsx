import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, it, vi } from 'vitest';
import { ContradictionsPanel } from '../features/cases/ContradictionsPanel';
import { MemoryRouter } from 'react-router-dom';
import { AuthProvider } from '../contexts/AuthContext';
import { ToastProvider } from '../components/ui/Toast';
import { api } from '../services/api';

const path = '/cases/7/contradictions';
const timestamp = '2026-11-20T13:12:00Z';
const finding = {
  key: 'test-key', rule: 'CALL_DURATION', deviceName: 'Handset',
  explanation: 'Two recorded call durations differ.',
  citations: [
    { evidenceId: 10, fileId: 1, recordRef: '/UFDR/call[1]', recordedAt: timestamp, observation: '18 s' },
    { evidenceId: 11, fileId: 1, recordRef: '/UFDR/call[2]', recordedAt: timestamp, observation: '74 s' }
  ],
  hypotheses: [{
    choice: 'FIRST_RECORD', explanation: 'The first duration may be correct.',
    supportingEvidenceIds: [10], conflictingEvidenceIds: [11], verificationStep: 'Check the native start and end times.'
  }]
};

function setup(canEdit: boolean) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
    <QueryClientProvider client={client}><AuthProvider><ToastProvider>
      <ContradictionsPanel caseId={7} canEdit={canEdit} />
    </ToastProvider></AuthProvider></QueryClientProvider>
  </MemoryRouter>);
}

afterEach(() => vi.restoreAllMocks());

it('shows cited hypotheses, opens the evidence, and saves a review to the current finding', async () => {
  let items: object[] = [];
  const get = vi.spyOn(api, 'get').mockImplementation((url) => {
    if (url === path) return Promise.resolve({ data: { scannedRecords: 2, eligibleRecords: 2, findings: [finding] } });
    if (url.endsWith('/reviews')) return Promise.resolve({ data: { items, hasNext: false } });
    return new Promise(() => undefined);
  });
  const post = vi.spyOn(api, 'post').mockImplementation(async (_, request) => {
    items = [Object.assign({ id: 1, reviewer: 'investigator', reviewedAt: timestamp }, request)];
    return { data: items[0] };
  });
  const user = userEvent.setup();
  setup(true);
  expect(await screen.findByText('Two recorded call durations differ.')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Supports · #10' }));
  const drawer = await screen.findByRole('dialog', { name: 'Evidence record' });
  await user.click(within(drawer).getByRole('button', { name: 'Close' }));

  await user.click(screen.getByRole('button', { name: 'Rescan evidence' }));
  expect(get.mock.calls.filter(([url]) => url === path)).toHaveLength(2);
  await user.selectOptions(screen.getByLabelText('Decision'), 'RESOLVED');
  await user.selectOptions(screen.getByLabelText('Corroborated record'), 'FIRST_RECORD');
  await user.type(screen.getByLabelText('Review note'), 'Checked native timestamps.');
  await user.click(screen.getByRole('button', { name: 'Save review' }));
  expect(post).toHaveBeenCalledWith(path + '/test-key/reviews', {
    decision: 'RESOLVED', choice: 'FIRST_RECORD', note: 'Checked native timestamps.'
  });
  expect(await within(screen.getByRole('list', { name: 'Review history' })).findByText('Resolved · First record')).toBeVisible();
});

it('shows history but only serves review controls to users with edit access', async () => {
  vi.spyOn(api, 'get').mockImplementation(async (url) => ({
    data: url === path
      ? { scannedRecords: 2, eligibleRecords: 2, findings: [finding] }
      : { items: [{ id: 1, decision: 'INVESTIGATING', note: 'Checking source.', reviewer: 'investigator', reviewedAt: timestamp }] }
  }));
  setup(false);
  expect(await screen.findByText('Checking source.')).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Save review' })).not.toBeInTheDocument();
});
