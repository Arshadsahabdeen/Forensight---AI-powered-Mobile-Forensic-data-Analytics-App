import { api, downloadFile } from '../../services/api';
import { compact } from '../../services/forensics';
import type { Page } from '../../types/api';

export interface GeoFilters {
  deviceId?: string; artifactType?: string; startTime?: string; endTime?: string; search?: string;
}

export interface Point {
  id: number; evidenceId: number; caseId: number; deviceId: number; deviceName: string;
  latitude: number; longitude: number; timestamp: string | null; source: string; accuracyMeters: number | null;
  artifactType: string; title: string | null; location: string | null; sourceFileId: number | null; sourceRecordRef: string | null;
  originalTimestamp: string | null; originalTimezone: string | null; timestampStatus: string;
}

export interface GeoAnalytics {
  locationCount: number; deviceCount: number; clusterCount: number; totalDistanceMeters: number;
  coOccurrenceCount: number; bySource: Record<string, number>; byDay: Record<string, number>; artifactTypes: string[]; analysisTruncated: boolean;
}

export interface MovementDevice {
  deviceId: number; deviceName: string; totalDistanceMeters: number; first: Point; last: Point; observations: Point[];
  segments: { fromEvidenceId: number; toEvidenceId: number; distanceMeters: number; elapsedSeconds: number; gap: boolean }[];
}

export interface Movement { devices: MovementDevice[]; totalDistanceMeters: number; analysisTruncated: boolean }

export interface Cluster {
  id: string | number; deviceId: number; deviceName: string; latitude: number; longitude: number;
  observationCount: number; visitCount: number; observedDwellSeconds: number; firstTimestamp: string | null;
  lastTimestamp: string | null; evidenceIds: number[];
  visits: { firstTimestamp: string; lastTimestamp: string; observedDwellSeconds: number; firstEvidenceId: number; lastEvidenceId: number }[];
}

export interface CoOccurrence {
  first: Point; second: Point; distanceMeters: number; timeDifferenceSeconds: number; explanation: string;
}

const root = (id: number) => '/cases/' + id + '/geospatial';
async function read<T>(caseId: number, path: string, params: GeoFilters & Record<string, unknown>, signal?: AbortSignal) {
  return (await api.get<T>(root(caseId) + path, { params: compact(params), signal })).data;
}
export const geo = {
  points: (id: number, filters: GeoFilters, page: number, size: number, signal?: AbortSignal) =>
    read<Page<Point>>(id, '/points', { ...filters, page, size }, signal),
  analytics: (id: number, filters: GeoFilters, radiusMeters: number, minObservations: number, distanceMeters: number, timeMinutes: number, gapMinutes: number, signal?: AbortSignal) =>
    read<GeoAnalytics>(id, '/analytics', { ...filters, radiusMeters, minObservations, distanceMeters, timeMinutes, gapMinutes }, signal),
  movement: (id: number, filters: GeoFilters, gapMinutes: number, signal?: AbortSignal) =>
    read<Movement>(id, '/movement', { ...filters, gapMinutes }, signal),
  clusters: (id: number, filters: GeoFilters, radiusMeters: number, minObservations: number, gapMinutes: number, signal?: AbortSignal) =>
    read<{ items: Cluster[]; analysisTruncated: boolean }>(id, '/clusters', { ...filters, radiusMeters, minObservations, gapMinutes }, signal),
  matches: (id: number, filters: GeoFilters, distanceMeters: number, timeMinutes: number, page: number, size: number, signal?: AbortSignal) =>
    read<Page<CoOccurrence> & { analysisTruncated: boolean }>(id, '/co-occurrences', { ...filters, distanceMeters, timeMinutes, page, size }, signal),
  export: (id: number, filters: GeoFilters) => downloadFile(root(id) + '/export', 'geospatial-' + id + '.csv', compact(filters))
};
