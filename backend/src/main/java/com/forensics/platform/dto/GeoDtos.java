package com.forensics.platform.dto;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class GeoDtos {
    private GeoDtos() {}

    public record Filters(
            Long deviceId,
            String artifactType,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant startTime,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant endTime,
            String search
    ) {}

    public record Point(
            long id, long evidenceId, long caseId, long deviceId, String deviceName,
            double latitude, double longitude, Instant timestamp, String source, Double accuracyMeters,
            String artifactType, String title, String location, Long sourceFileId, String sourceRecordRef,
            String originalTimestamp, String originalTimezone, String timestampStatus
    ) {}

    public record PointPage(List<Point> items, int page, int size, long totalElements, long totalPages) {}

    public record Segment(long fromEvidenceId, long toEvidenceId, double distanceMeters, long elapsedSeconds, boolean gap) {}

    public record DeviceMovement(
            long deviceId, String deviceName, double totalDistanceMeters,
            Point first, Point last, List<Point> observations, List<Segment> segments
    ) {}

    public record Movement(List<DeviceMovement> devices, double totalDistanceMeters, boolean analysisTruncated) {}

    public record Visit(Instant firstTimestamp, Instant lastTimestamp, long observedDwellSeconds,
                        long firstEvidenceId, long lastEvidenceId) {}

    public record Cluster(
            String id, long deviceId, String deviceName, double latitude, double longitude,
            int observationCount, int visitCount, long observedDwellSeconds,
            Instant firstTimestamp, Instant lastTimestamp, List<Long> evidenceIds, List<Visit> visits
    ) {}

    public record Clusters(List<Cluster> items, boolean analysisTruncated) {}

    public record CoOccurrence(Point first, Point second, double distanceMeters, long timeDifferenceSeconds, String explanation) {}

    public record CoOccurrences(
            List<CoOccurrence> items, int page, int size, long totalElements, long totalPages, boolean analysisTruncated
    ) {}

    public record Analytics(
            long locationCount, long deviceCount, int clusterCount, double totalDistanceMeters, long coOccurrenceCount,
            Map<String, Long> bySource, Map<String, Long> byDay, List<String> artifactTypes, boolean analysisTruncated
    ) {}
}
