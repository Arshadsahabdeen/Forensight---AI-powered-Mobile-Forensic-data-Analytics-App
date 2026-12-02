import { api, downloadFile } from '../../services/api';
import { compact } from '../../services/forensics';
import type { Count } from '../investigation/common';

export interface Filters {
  deviceId?: string; from?: string; to?: string; contact?: string; direction?: string; application?: string; type?: string; search?: string;
}
export interface Communication {
  id: number; evidenceId: number; deviceId: number; deviceName: string; sender: string | null; receiver: string | null; contact: string | null;
  direction: string; type: string; timestamp: string | null; durationSeconds: number | null; application: string;
  content: string | null; originalReference: string | null;
}
export interface Stats {
  total: number; incoming: number; outgoing: number; missed: number; totalCallDurationSeconds: number;
  contacts: { contact: string; count: number }[]; applications: Count[]; directions: Count[]; daily: Count[]; hourly: Count[]; weekdays: Count[];
}
export interface Cell { dayOfWeek: number; hour: number; count: number }
export interface Paged<T> { content: T[]; totalElements: number; totalPages: number; page: number; size: number }
export interface GraphNode {
  id: string; label: string; type: string; degreeCentrality: number; betweennessCentrality: number; community: number; evidenceIds: number[];
}
export interface GraphEdge {
  id: string; source: string; target: string; weight: number; type: string; communicationTypes: string[];
  totalDurationSeconds: number; firstSeen: string | null; lastSeen: string | null; evidenceIds: number[];
}
export interface Graph {
  nodes: GraphNode[]; edges: GraphEdge[]; truncated: boolean; sharedContacts: { contact: string; deviceIds: number[]; evidenceIds: number[] }[]; disclaimer: string;
}
export interface Behavior {
  sufficientData: boolean; baselineStart: string | null; recentStart: string | null; end: string | null;
  findings: { type: string; deviceId: number | null; description: string; observedValue: number | string | null; expectedBaseline: number | string | null; evidenceIds: number[] }[];
}
export const reviewStatuses = ['NEW', 'REVIEWED', 'RELEVANT', 'DISMISSED', 'NEEDS_INVESTIGATION'] as const;
export type ReviewStatus = typeof reviewStatuses[number];
export interface Review { previousStatus: string; status: string; notes: string | null; reviewedBy: string; reviewedAt: string }
export interface Anomaly {
  id: number; deviceId: number; type: string; windowStart: string | null; windowEnd: string | null; score: number;
  observedValue: number | string | null; expectedBaseline: number | string | null; explanation: string; evidenceIds: number[];
  status: ReviewStatus; notes: string | null; detectedAt: string; reviewedAt: string | null; reviewedBy: number | string | null; method: string;
}
export interface Incident {
  incident: string; before: Stats; after: Stats; newContacts: string[]; anomalies: Anomaly[];
  devices: { deviceId: number; deviceName: string; before: number; after: number }[]; evidenceIds: number[];
}

const root = (id: number) => '/cases/' + id + '/communications';
async function read<T>(caseId: number, path: string, params: Filters & Record<string, unknown>, signal?: AbortSignal) {
  return (await api.get<T>(root(caseId) + path, { params: compact(params), signal })).data;
}
export const communications = {
  records: (id: number, params: Filters, page: number, size: number, cell?: Pick<Cell, 'dayOfWeek' | 'hour'>, signal?: AbortSignal) =>
    read<Paged<Communication>>(id, '/records', { ...params, ...cell, page, size }, signal),
  stats: (id: number, params: Filters, signal?: AbortSignal) => read<Stats>(id, '/stats', { ...params }, signal),
  heatmap: (id: number, params: Filters, signal?: AbortSignal) => read<Cell[]>(id, '/heatmap', { ...params }, signal),
  graph: (id: number, params: Filters, signal?: AbortSignal) => read<Graph>(id, '/graph', { ...params }, signal),
  behavior: (id: number, params: Filters, baselineDays: number, recentDays: number, signal?: AbortSignal) =>
    read<Behavior>(id, '/behavior', { ...params, baselineDays, recentDays }, signal),
  incident: (id: number, params: Filters, incident: string, beforeHours: number, afterHours: number, signal?: AbortSignal) =>
    read<Incident>(id, '/incident', { ...params, incident, beforeHours, afterHours }, signal),
  anomalies: (id: number, params: Filters, page: number, size: number, signal?: AbortSignal) =>
    read<Paged<Anomaly>>(id, '/anomalies', { ...params, page, size }, signal),
  detect: async (id: number, params: Filters, sensitivity: number, baselineDays: number) =>
    (await api.post<{ method: string; sufficientData: boolean; anomalies: Anomaly[] }>(root(id) + '/anomalies/detect', null,
      { params: compact({ ...params, sensitivity, baselineDays }) })).data,
  review: async (caseId: number, id: number, status: ReviewStatus, notes: string) =>
    (await api.patch<Anomaly>(root(caseId) + '/anomalies/' + id, { status, notes })).data,
  reviews: (caseId: number, id: number, signal?: AbortSignal) => read<Review[]>(caseId, '/anomalies/' + id + '/reviews', {}, signal),
  export: (id: number, params: Filters, cell?: Pick<Cell, 'dayOfWeek' | 'hour'>) =>
    downloadFile(root(id) + '/export', 'communications-' + id + '.csv', compact({ ...params, ...cell }))
};
