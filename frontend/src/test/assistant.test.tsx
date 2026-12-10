import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ToastProvider } from '../components/ui/Toast';
import { AuthProvider } from '../contexts/AuthContext';
import AssistantPage from '../features/assistant/AssistantPage';
import { CopilotDock } from '../features/assistant/CopilotDock';
import { api } from '../services/api';
import type { AssistantResponse, AssistantStatus, CaseAnalysis } from '../types/api';

const timestamp = '2025-01-13T09:30:00Z';
const engineStatus: AssistantStatus = {
  reachable: true, engine: 'deterministic', provider: null, model: null,
  llmConfigured: false, externalProcessingAllowed: false, message: 'Evidence analysis available.', serviceUrl: ''
};
const overview: CaseAnalysis = {
  caseId: 1, caseNumber: 'TEST-1', caseTitle: 'First test case', generatedAt: timestamp,
  evidenceCount: 1, deviceCount: 1, fileCount: 1, summary: 'One dated observation in the first case.',
  sections: [{
    id: 'timing', title: 'Timeline', description: 'Dated observations.',
    items: [{ title: 'First call', detail: 'Observed at 09:30 UTC.', evidenceIds: [80], relatedCaseId: null }]
  }, {
    id: 'related-cases', title: 'Related cases', description: 'Cases with shared records.',
    items: [{ title: 'TEST-2', detail: 'Contains a shared contact.', evidenceIds: [], relatedCaseId: 2 }]
  }],
  limitations: ['The call time does not establish causation.']
};

function mount(view = <AssistantPage />, path = '/assistant') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 60_000 } } });
  client.setQueryData(['case', 1], { devices: [{ id: 7, deviceName: 'Test handset' }], canEdit: true });
  client.setQueryData(['case', 2], { devices: [], canEdit: false });
  client.setQueryData(['cases', 'picker'], { items: [
    { id: 1, caseNumber: 'TEST-1', title: 'First test case' },
    { id: 2, caseNumber: 'TEST-2', title: 'Second test case' }
  ] });
  client.setQueryData(['assistant-status'], engineStatus);
  render(<MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
    <QueryClientProvider client={client}><AuthProvider><ToastProvider>{view}</ToastProvider></AuthProvider></QueryClientProvider>
  </MemoryRouter>);
}

afterEach(() => vi.restoreAllMocks());

it('shows a readable Copilot lead and reveals supporting evidence on demand', async () => {
  const answer: AssistantResponse = {
    task: 'ASK', engine: 'local-case-analysis', model: null, status: 'COMPLETED',
    answer: 'Time to review\nTwo device observations are worth checking.\n\nThe event time is unconfirmed.',
    answerIsAiGenerated: false, statements: [{ text: 'Recorded observations', kind: 'INFERENCE', evidenceIds: [80, 81] }],
    entities: [], citations: [], limitations: [], disclaimer: '',
    evidenceConsidered: 2, evidenceAvailable: 2, droppedUngroundedItems: 0, generatedAt: timestamp
  };
  const post = vi.spyOn(api, 'post').mockResolvedValueOnce({ data: answer });
  vi.spyOn(api, 'get').mockImplementation(() => new Promise(() => undefined));
  const user = userEvent.setup();
  mount(<CopilotDock />, '/cases/1');
  await user.click(screen.getByRole('button', { name: 'Copilot' }));
  await user.type(screen.getByLabelText('Ask the Copilot'), 'What happened?');
  await user.click(screen.getByRole('button', { name: 'Send' }));
  expect(await screen.findByRole('heading', { name: 'Time to review' })).toBeVisible();
  expect(screen.getByText('The event time is unconfirmed.')).toBeVisible();
  expect(screen.getByLabelText('Open evidence 80')).not.toBeVisible();
  post.mockResolvedValueOnce({ data: {
    ...answer, engine: 'gemini', model: 'gemini-3.1-flash-lite', answerIsAiGenerated: true,
    answer: 'The two observations were close in time.'
  } });
  await user.type(screen.getByLabelText('Ask the Copilot'), 'Why?{Enter}');
  expect(await screen.findByText('Answered by Gemini')).toBeVisible();
  expect(post).toHaveBeenLastCalledWith('/cases/1/copilot', {
    question: 'Why?', previousQuestions: ['What happened?']
  });
  const firstReply = within(screen.getAllByRole('article')[0]);
  await user.click(firstReply.getByText('Supporting evidence (2)'));
  const source = firstReply.getByRole('button', { name: 'Open evidence 80' });
  expect(source).toBeVisible();
  await user.click(source);
  expect(await screen.findByRole('dialog', { name: 'Evidence record' })).toBeVisible();
});

describe('Forensight Assistant', () => {
  it('shows a Gemini interpretation with links to local evidence', async () => {
    vi.spyOn(api, 'get').mockImplementation(async (url) => {
      if (url === '/cases/1/assistant/narrative') {
        return { data: { status: 'GEMINI', points: [{ text: 'The observed timing warrants follow-up.', evidenceIds: [80] }] } };
      }
      if (url === '/cases/1/assistant/analysis') return { data: overview };
      return new Promise(() => undefined);
    });
    const user = userEvent.setup();
    mount();
    await user.selectOptions(screen.getByLabelText('Case'), '1');
    expect(await screen.findByText('The observed timing warrants follow-up.')).toBeVisible();
    await user.click(within(screen.getByRole('region', { name: 'Gemini summary' })).getByRole('button', { name: 'Open evidence 80' }));
    expect(await screen.findByRole('dialog', { name: 'Evidence record' })).toBeVisible();
  });

  it('loads the selected case automatically and exposes the supporting record and related case', async () => {
    const requests = vi.spyOn(api, 'get').mockImplementation((url) => {
      if (url === '/cases/1/assistant/analysis') return Promise.resolve({ data: overview });
      return new Promise(() => undefined);
    });
    const user = userEvent.setup();
    mount();
    expect(requests).not.toHaveBeenCalledWith('/cases/1/assistant/analysis', expect.anything());
    await user.selectOptions(screen.getByLabelText('Case'), '1');
    expect(await screen.findByText('One dated observation in the first case.')).toBeVisible();
    expect(screen.getByText('The call time does not establish causation.')).not.toBeVisible();
    const section = (title: string) => screen.getByText((_, node) => node?.tagName === 'SUMMARY' && !!node.textContent?.startsWith(title));
    await user.click(section('Evidence limitations'));
    expect(screen.getByText('The call time does not establish causation.')).toBeVisible();
    await user.click(section('Related cases'));
    expect(screen.getByRole('link', { name: 'Open related case TEST-2' })).toHaveAttribute('href', '/cases/2?tab=assistant');
    await user.click(section('Timeline'));
    await user.click(screen.getByRole('button', { name: 'Open evidence 80' }));
    expect(await screen.findByRole('dialog', { name: 'Evidence record' })).toBeVisible();
    expect(requests).toHaveBeenCalledWith('/evidence/80');
  });

  it('uses Ask for free text and clears the first case’s answer when switching cases', async () => {
    vi.spyOn(api, 'get').mockImplementation(async (url) => ({ data: url === '/cases/1/assistant/analysis'
      ? overview
      : { ...overview, caseId: 2, summary: 'This is the second case.', sections: [] } }));
    const answer: AssistantResponse = {
      task: 'ASK', engine: 'deterministic', model: null, status: 'COMPLETED', answer: 'An answer about the first case.',
      answerIsAiGenerated: false, statements: [], entities: [], citations: [], limitations: [], disclaimer: '',
      evidenceConsidered: 1, evidenceAvailable: 1, droppedUngroundedItems: 0, generatedAt: timestamp
    };
    const post = vi.spyOn(api, 'post').mockResolvedValue({ data: answer });
    const user = userEvent.setup();
    mount();
    await user.selectOptions(screen.getByLabelText('Case'), '1');
    const input = screen.getByLabelText('Question or search text');
    await user.type(input, 'What happened at the gate?');
    await user.click(screen.getByRole('button', { name: 'Ask question' }));
    expect(await screen.findByText(answer.answer)).toBeVisible();
    expect(post).toHaveBeenCalledWith('/cases/1/assistant', expect.objectContaining({ task: 'ASK', question: 'What happened at the gate?' }));

    await user.selectOptions(screen.getByLabelText('Case'), '2');
    expect(screen.queryByText(answer.answer)).not.toBeInTheDocument();
    expect(screen.getByLabelText('Question or search text')).toHaveValue('');
    expect(await screen.findByText('This is the second case.')).toBeVisible();
    expect(screen.queryByText('One dated observation in the first case.')).not.toBeInTheDocument();
  });

  it('allows retrying an unavailable analysis and refreshing the recovered briefing', async () => {
    let attempt = 0;
    const request = vi.spyOn(api, 'get').mockImplementation(async (url) => {
      if (url === '/cases/1/assistant/narrative') return { data: { status: 'LOCAL', points: [] } };
      attempt += 1;
      if (attempt === 1) throw new Error('Service unavailable');
      return { data: attempt === 2 ? overview : { ...overview, summary: 'Updated after refresh.' } };
    });
    const user = userEvent.setup();
    mount();
    await user.selectOptions(screen.getByLabelText('Case'), '1');
    await user.click(await screen.findByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(overview.summary)).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Refresh analysis' }));
    expect(await screen.findByText('Updated after refresh.')).toBeVisible();
    await waitFor(() => expect(request.mock.calls.filter(([url]) => url === '/cases/1/assistant/analysis')).toHaveLength(3));
  });

  it('lets investigators edit a suggested question before submitting it', async () => {
    vi.spyOn(api, 'get').mockResolvedValue({ data: overview });
    const user = userEvent.setup();
    mount();
    await user.selectOptions(screen.getByLabelText('Case'), '1');
    await user.click(screen.getByRole('button', { name: 'Timeline' }));
    const question = screen.getByLabelText('Question or search text');
    expect(question).toHaveValue('What is the evidence time window and timeline?');
    await user.type(question, ' Focus on the gate.');
    expect(question).toHaveValue('What is the evidence time window and timeline? Focus on the gate.');
  });
});
