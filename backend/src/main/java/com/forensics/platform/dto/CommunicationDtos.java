package com.forensics.platform.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.Instant;
import java.util.List;

public final class CommunicationDtos {
    private CommunicationDtos() {}

    public record Filter(Long deviceId, Instant from, Instant to, String contact, String direction,
                         String application, String type, String search) {
        public static Filter all() {
            return new Filter(null, null, null, null, null, null, null, null);
        }

        public Filter window(Instant start, Instant end) {
            return new Filter(deviceId, start, end, contact, direction, application, type, search);
        }
    }

    public record ResultPage<T>(List<T> content, long totalElements, long totalPages, int page, int size) {
        public static <T> ResultPage<T> of(List<T> content, long total, int page, int size) {
            return new ResultPage<>(content, total, Math.ceilDiv(total, size), page, size);
        }
    }

    public record CommunicationRecord(long id, long evidenceId, long deviceId, String deviceName, String sender,
                                      String receiver, String contact, String direction, String type, Instant timestamp,
                                      Long durationSeconds, String application, String content,
                                      String originalReference, Long sourceFileId, String originalTimestamp,
                                      String originalTimezone, String phoneNumber, String contactName,
                                      String originalContact, String originalDirection, String originalApplication,
                                      long caseId, String timestampStatus, String communicationGroup) {}

    public record ContactCount(String contact, long count) {}
    public record Bucket(String label, long count) {}
    public record HeatCell(int dayOfWeek, int hour, long count) {}
    public record Stats(long total, long incoming, long outgoing, long missed, long totalCallDurationSeconds,
                        List<ContactCount> contacts, List<Bucket> applications, List<Bucket> directions,
                        List<Bucket> daily, List<Bucket> hourly, List<Bucket> weekdays) {}

    public record Node(String id, String label, String type, double degreeCentrality, double betweennessCentrality,
                       int community, List<Long> evidenceIds) {}
    public record Edge(String id, String source, String target, int weight, String type, List<String> communicationTypes,
                       long totalDurationSeconds, Instant firstSeen, Instant lastSeen, List<Long> evidenceIds) {}
    public record SharedContact(String contact, List<Long> deviceIds, List<Long> evidenceIds) {}
    public record Graph(List<Node> nodes, List<Edge> edges, boolean truncated, List<SharedContact> sharedContacts,
                        String disclaimer) {}

    public record BehavioralFinding(String type, Long deviceId, String description, double observedValue,
                                    double expectedBaseline, List<Long> evidenceIds) {}
    public record Behavior(boolean sufficientData, Instant baselineStart, Instant recentStart, Instant end,
                           List<BehavioralFinding> findings) {}
    public record DeviceComparison(long deviceId, String deviceName, long before, long after) {}
    public record Incident(Instant incident, Stats before, Stats after, List<String> newContacts,
                           List<Anomaly> anomalies, List<DeviceComparison> devices, List<Long> evidenceIds) {}

    public enum ReviewStatus { NEW, REVIEWED, RELEVANT, DISMISSED, NEEDS_INVESTIGATION }
    public record ReviewRequest(ReviewStatus status, String notes) {}
    public record Review(String previousStatus, String status, String notes, String reviewedBy, Instant reviewedAt) {}
    public record Anomaly(long id, long deviceId, String type, Instant windowStart, Instant windowEnd, double score,
                          double observedValue, double expectedBaseline, String explanation, List<Long> evidenceIds,
                          ReviewStatus status, String notes, Instant detectedAt, Instant reviewedAt, String reviewedBy,
                          String method) {}
    public record Detection(String method, boolean sufficientData, List<Anomaly> anomalies) {}

    public record AnalysisRecord(long evidenceId, long deviceId,
                                 @JsonFormat(shape = JsonFormat.Shape.STRING) Instant timestamp, String direction, String contact,
                                 String application, Long durationSeconds, String type) {}
    public record AnalysisRequest(List<AnalysisRecord> records, double sensitivity, int baselineDays) {}
    public record AnalysisResult(String method, boolean sufficientData, List<AnalysisAnomaly> anomalies) {}
    public record AnalysisAnomaly(long deviceId, String type, Instant windowStart, Instant windowEnd, double score,
                                  double observedValue, double expectedBaseline, String explanation,
                                  List<Long> evidenceIds) {}
}

