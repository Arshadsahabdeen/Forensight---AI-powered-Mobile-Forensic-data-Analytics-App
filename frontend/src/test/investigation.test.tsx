import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { ToastProvider } from '../components/ui/Toast';
import CommunicationsPage from '../features/communications/CommunicationsPage';
import { communications, type Anomaly, type Stats } from '../features/communications/communicationsApi';
import GeospatialPage from '../features/geospatial/GeospatialPage';
import RelationshipsPage from '../features/relationships/RelationshipsPage';
import { api } from '../services/api';
import { geo, type Point } from '../features/geospatial/geospatialApi';

vi.mock('../features/evidence/EvidenceDrawer', () => ({
  EvidenceDrawer: ({ evidenceId }: { evidenceId: number | null }) => evidenceId == null ? null : <div role="dialog">Evidence {evidenceId}</div>
}));
vi.mock('../features/geospatial/EvidenceMap', () => ({
  EvidenceMap: ({ points, onSelect }: { points: Point[]; onSelect: (point: Point) => void }) =>
    <section aria-label="Geospatial evidence map">{points.map((point) => <button key={point.id} onClick={() => onSelect(point)}>Marker {point.id}</button>)}</section>
}));

const device = { id: 7, deviceName: 'Test handset' };
const timestamp = '2025-01-13T09:30:00Z';
const stats: Stats = {
  total: 1, incoming: 1, outgoing: 0, missed: 0, totalCallDurationSeconds: 70,
  contacts: [{ contact: '+15555550100', count: 1 }], applications: [{ label: 'Phone', count: 1 }],
  directions: [{ label: 'INCOMING', count: 1 }], daily: [{ label: '2025-01-13', count: 1 }], hourly: [], weekdays: []
};
const point: Point = {
  id: 8, evidenceId: 80, caseId: 1, deviceId: 7, deviceName: device.deviceName, latitude: 40.71, longitude: -74.02,
  timestamp, source: 'GPS', accuracyMeters: 12, artifactType: 'Location', title: 'Test location', location: 'Test location', sourceFileId: 2,
  sourceRecordRef: 'Location/8', originalTimestamp: timestamp, originalTimezone: 'UTC', timestampStatus: 'EXACT'
};
const nextPoint = { ...point, id: 9, evidenceId: 90, latitude: 40.72, timestamp: '2025-01-13T11:30:00Z' };
const emptyStats = { ...stats, total: 0, contacts: [], daily: [], applications: [], directions: [] };

function mount(page: ReactNode, path: string, canEdit = true) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 60_000 } } });
  client.setQueryData(['case', 1], { overview: { id: 1 }, devices: [device], canEdit });
  client.setQueryData(['cases', 'picker'], { items: [{ id: 1, caseNumber: 'TEST', title: 'Test case' }] });
  return render(<MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
    <QueryClientProvider client={client}><ToastProvider>{page}</ToastProvider></QueryClientProvider>
  </MemoryRouter>);
}

afterEach(() => vi.restoreAllMocks());

describe('Relationships', () => {
  it('automatically scans the selected case and opens a suggested comparison', async () => {
    const request = vi.spyOn(api, 'get').mockImplementation(async (url) => {
      if (url === '/cases/1/correlations/related-cases') return { data: {
        accessibleCases: 1, casesScanned: 1, limited: false,
        relatedCases: [{ investigation: { id: 2, caseNumber: 'CHECK', title: 'Comparison case' }, totalSignals: 1, exactSignals: 1, signalLabels: ['+12025550130'] }]
      } };
      if (url === '/cases/1/correlations') return { data: {
        entities: [], relationships: [], comparisons: [{
          first: { id: 1, caseNumber: 'TEST', title: 'Test case' }, second: { id: 2, caseNumber: 'CHECK', title: 'Comparison case' },
          firstRecords: 12, secondRecords: 14, totalSignals: 0, exactSignals: 0, signals: []
        }]
      } };
      throw new Error('Unexpected API call ' + url);
    });
    mount(<RelationshipsPage />, '/relationships');
    const user = userEvent.setup();
    await user.click(await screen.findByRole('link', { name: 'Compare with Comparison case' }));
    expect(await screen.findByText('These cases are not related based on the available evidence.')).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Summarize' }));
    expect(screen.getByRole('region', { name: 'Comparison findings' }))
      .toHaveTextContent('These cases are not related based on the available evidence.');
    expect(request.mock.calls.some(([url]) => url.includes('/narrative'))).toBe(false);
    expect(request).toHaveBeenCalledWith('/cases/1/correlations/related-cases', expect.anything());
    expect(request).toHaveBeenCalledWith('/cases/1/correlations', expect.objectContaining({ params: expect.objectContaining({ compareCaseIds: '2' }) }));
  });
});

describe('Geospatial Investigation', () => {
  it('opens original evidence and seeks across a flagged location gap', async () => {
    const points = vi.spyOn(geo, 'points').mockResolvedValue({ items: [point, nextPoint], totalElements: 2, totalPages: 1, page: 0, size: 25 });
    vi.spyOn(geo, 'analytics').mockResolvedValue({
      locationCount: 2, deviceCount: 1, clusterCount: 0, totalDistanceMeters: 1120,
      coOccurrenceCount: 0, byDay: {}, bySource: {}, artifactTypes: ['Location'], analysisTruncated: false
    });
    vi.spyOn(geo, 'movement').mockResolvedValue({
      devices: [{ deviceId: 7, deviceName: device.deviceName, first: point, last: nextPoint, observations: [point, { ...point, id: 10, evidenceId: 100, location: 'Intermediate site', timestamp: '2025-01-13T09:45:00Z' }, nextPoint], totalDistanceMeters: 1120,
        segments: [
          { fromEvidenceId: 80, toEvidenceId: 100, distanceMeters: 0, elapsedSeconds: 900, gap: false },
          { fromEvidenceId: 100, toEvidenceId: 90, distanceMeters: 1120, elapsedSeconds: 6300, gap: true }
        ] }],
      totalDistanceMeters: 1120, analysisTruncated: false
    });
    vi.spyOn(geo, 'clusters').mockResolvedValue({ items: [], analysisTruncated: false });
    const user = userEvent.setup();
    mount(<GeospatialPage />, '/geospatial?caseId=1&deviceId=7');
    expect(screen.getByLabelText('Device')).toHaveValue('7');
    const marker = await screen.findByRole('button', { name: 'Marker 8' });
    await user.click(screen.getByRole('button', { name: 'Summarize' }));
    const gist = await screen.findByRole('region', { name: 'Location findings' });
    expect(gist).toHaveTextContent('Test handset was recorded at Test location');
    expect(gist).toHaveTextContent('Intermediate site');
    expect(gist).toHaveTextContent('11:30:00 UTC');
    expect(gist).toHaveTextContent('gap in the records');
    expect(within(gist).getByRole('button', { name: 'Open evidence 80' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Hide summary' }));
    await user.click(marker);
    const detail = screen.getByRole('heading', { name: 'Location record' }).closest('section')!;
    expect(within(detail).getByText('±12 m')).toBeInTheDocument();
    await user.click(within(detail).getByRole('button', { name: 'Open evidence 80' }));
    expect(screen.getByRole('dialog')).toHaveTextContent('Evidence 80');

    await user.click(screen.getByRole('tab', { name: 'Movement timeline' }));
    await user.click(screen.getByRole('button', { name: /11:30:00/ }));
    expect(screen.getByRole('slider')).toHaveAttribute('aria-valuetext', expect.stringContaining('11:30:00'));
    expect(screen.getByText('This segment crosses a large observation gap.')).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Playback speed'), '4');
    await user.click(screen.getByRole('button', { name: 'Play' }));
    expect(screen.getByRole('button', { name: 'Pause' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('slider')).toHaveAttribute('aria-valuetext', expect.stringContaining('11:30:00')), { timeout: 1600 });
    expect(points).toHaveBeenCalledWith(1, expect.objectContaining({ deviceId: '7' }), 0, 25, expect.any(AbortSignal));
  });
});

describe('Communication Intelligence', () => {
  it('drills into heatmap records and exports their scope', async () => {
    vi.spyOn(communications, 'stats').mockResolvedValue(stats);
    vi.spyOn(communications, 'heatmap').mockResolvedValue([{ dayOfWeek: 1, hour: 9, count: 1 }]);
    const records = vi.spyOn(communications, 'records').mockResolvedValue({ page: 0, size: 25, totalPages: 1, totalElements: 1, content: [{
      id: 8, evidenceId: 80, deviceId: 7, deviceName: device.deviceName, contact: '+15555550100',
      sender: '+15555550100', receiver: null, direction: 'INCOMING', type: 'CALL', timestamp,
      durationSeconds: 70, application: 'Phone', content: null, originalReference: 'Call/8'
    }] });
    const graph = vi.spyOn(communications, 'graph').mockResolvedValue({
      nodes: ['+15555550100', 'Other account'].map((label, id) => ({
        id: String(id), label, type: 'ACCOUNT', degreeCentrality: 1, betweennessCentrality: 0, community: 1, evidenceIds: [80]
      })),
      edges: [{ id: 'call', source: '0', target: '1', weight: 1, type: 'COMMUNICATION_RECORD',
        communicationTypes: ['CALL'], totalDurationSeconds: 70, firstSeen: timestamp, lastSeen: timestamp, evidenceIds: [80] }],
      truncated: false, sharedContacts: [], disclaimer: ''
    });
    const exportCsv = vi.spyOn(communications, 'export').mockResolvedValue(undefined);
    const user = userEvent.setup();
    mount(<CommunicationsPage />, '/communications?caseId=1&deviceId=7');
    expect(graph).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Summarize' }));
    const gist = await screen.findByRole('region', { name: 'Communication findings' });
    expect(await within(gist).findByText(/appear together in 1 communication record/)).toHaveTextContent('Other account');
    expect(gist).toHaveTextContent('Lead to review');
    expect(graph).toHaveBeenCalledWith(1, expect.objectContaining({ deviceId: '7' }), expect.any(AbortSignal));
    await user.click(screen.getByRole('button', { name: 'Hide summary' }));
    await user.click(await screen.findByRole('button', { name: 'Monday, 09:00 UTC, 1 record' }));
    expect(records).toHaveBeenLastCalledWith(1, expect.objectContaining({ deviceId: '7' }), 0, 25, { dayOfWeek: 1, hour: 9 }, expect.any(AbortSignal));
    await user.click(await screen.findByRole('button', { name: 'Open evidence 80' }));
    expect(screen.getByRole('dialog')).toHaveTextContent('Evidence 80');
    await user.click(screen.getByRole('button', { name: 'Export communications' }));
    expect(exportCsv).toHaveBeenCalledWith(1, expect.objectContaining({ deviceId: '7' }), { dayOfWeek: 1, hour: 9 });
  });

  it('loads an incident from the timeline URL and preserves seconds on the API call', async () => {
    vi.spyOn(communications, 'stats').mockResolvedValue(emptyStats);
    const incident = '2025-01-13T09:30:15Z';
    const run = vi.spyOn(communications, 'incident').mockResolvedValue({ incident, before: emptyStats, after: stats,
      newContacts: ['+15555550100'], anomalies: [], devices: [], evidenceIds: [] });
    mount(<CommunicationsPage />, '/communications?caseId=1&incident=' + encodeURIComponent(incident));
    expect(screen.getByRole('tab', { name: 'Incident comparison' })).toHaveAttribute('aria-selected', 'true');
    await screen.findByText('New contacts after the incident');
    expect(run).toHaveBeenCalledWith(1, expect.any(Object), '2025-01-13T09:30:15.000Z', 24, 24, expect.any(AbortSignal));
  });

  it('saves an anomaly review and reloads the persisted decision', async () => {
    vi.spyOn(communications, 'stats').mockResolvedValue(stats);
    vi.spyOn(communications, 'heatmap').mockResolvedValue([]);
    vi.spyOn(communications, 'records').mockResolvedValue({ page: 0, size: 25, totalPages: 0, totalElements: 0, content: [] });
    let anomaly: Anomaly = {
      id: 301, deviceId: 7, type: 'ELEVATED_ACTIVITY', windowStart: timestamp, windowEnd: timestamp, score: 0.7,
      observedValue: 15, expectedBaseline: 2, explanation: 'Observed volume exceeded the historical baseline.',
      evidenceIds: [80], status: 'NEW', notes: null, detectedAt: timestamp, reviewedAt: null, reviewedBy: null, method: 'STATISTICAL'
    };
    vi.spyOn(communications, 'anomalies').mockImplementation(async () => ({ page: 0, size: 10, totalElements: 1, totalPages: 1, content: [anomaly] }));
    const review = vi.spyOn(communications, 'review').mockImplementation(async (_caseId, _id, status, notes) => {
      anomaly = { ...anomaly, status, notes, reviewedAt: timestamp, reviewedBy: 'investigator' };
      return anomaly;
    });
    const user = userEvent.setup();
    mount(<CommunicationsPage />, '/communications?caseId=1');
    await user.click(screen.getByRole('tab', { name: 'Anomaly review' }));
    await user.click(await screen.findByText('Edit review'));
    await user.selectOptions(screen.getByLabelText('Review status'), 'RELEVANT');
    await user.type(screen.getByLabelText('Investigator notes'), 'Compare with timeline.');
    await user.click(screen.getByRole('button', { name: 'Save review' }));
    expect(review).toHaveBeenCalledWith(1, 301, 'RELEVANT', 'Compare with timeline.');
    await screen.findByText('Anomaly review saved.');
    expect(await screen.findByText('Relevant', { selector: 'span' })).toBeVisible();
  });
});
