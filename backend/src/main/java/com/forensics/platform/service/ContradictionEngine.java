package com.forensics.platform.service;

import com.forensics.platform.dto.ContradictionDtos.*;
import com.forensics.platform.entity.TimestampStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

final class ContradictionEngine {
    static final int RECORD_LIMIT = 5000;
    static final int FINDING_LIMIT = 100;
    private static final Duration LOCATION_WINDOW = Duration.ofMinutes(5);
    private static final double MIN_SEPARATION_METERS = 500;
    private static final double MAX_SPEED_METERS_PER_SECOND = 150;
    private static final long DURATION_TOLERANCE_SECONDS = 5;

    private ContradictionEngine() {}

    static Scan scan(List<Observation> rows) {
        int scanned = Math.min(rows.size(), RECORD_LIMIT);
        Map<Long, List<Observation>> locations = new TreeMap<>();
        Map<CallKey, List<Observation>> calls = new LinkedHashMap<>();
        int eligible = 0;
        for (Observation row : rows.subList(0, scanned).reversed()) {
            if (row.fileId() == null || row.recordRef() == null || row.recordRef().isBlank()) continue;
            boolean location = usableLocation(row);
            CallKey call = callKey(row);
            if (location) locations.computeIfAbsent(row.deviceId(), ignored -> new ArrayList<>()).add(row);
            if (call != null) calls.computeIfAbsent(call, ignored -> new ArrayList<>()).add(row);
            if (location || call != null) eligible++;
        }

        List<Finding> findings = new ArrayList<>();
        for (List<Observation> points : locations.values()) {
            points.sort(Comparator.comparing(ContradictionEngine::locationTime).thenComparing(Observation::id));
            for (int i = 0; i < points.size(); i++) {
                Observation first = points.get(i);
                for (int j = i + 1; j < points.size(); j++) {
                    Observation second = points.get(j);
                    Duration gap = Duration.between(locationTime(first), locationTime(second));
                    if (gap.compareTo(LOCATION_WINDOW) > 0) break;
                    if (sameSourceRecord(first, second)) continue;
                    double distance = GeoAnalysis.distanceMeters(first.latitude(), first.longitude(),
                            second.latitude(), second.longitude());
                    double separation = distance - first.accuracyMeters() - second.accuracyMeters();
                    double seconds = gap.toNanos() / 1_000_000_000.0;
                    if (separation >= MIN_SEPARATION_METERS && separation > seconds * MAX_SPEED_METERS_PER_SECOND) {
                        if (findings.size() == FINDING_LIMIT) return new Scan(scanned, eligible, rows.size() > scanned, true, findings);
                        findings.add(locationFinding(first, second, separation, seconds));
                    }
                }
            }
        }
        for (Map.Entry<CallKey, List<Observation>> group : calls.entrySet()) {
            List<Observation> records = group.getValue();
            for (int i = 0; i < records.size(); i++) {
                Observation first = records.get(i);
                for (int j = i + 1; j < records.size(); j++) {
                    Observation second = records.get(j);
                    if (sameSourceRecord(first, second)) continue;
                    if (Math.abs(first.durationSeconds() - second.durationSeconds()) > DURATION_TOLERANCE_SECONDS) {
                        if (findings.size() == FINDING_LIMIT) return new Scan(scanned, eligible, rows.size() > scanned, true, findings);
                        findings.add(callFinding(first, second, group.getKey()));
                    }
                }
            }
        }
        return new Scan(scanned, eligible, rows.size() > scanned, false, findings);
    }

    private static boolean sameSourceRecord(Observation a, Observation b) {
        return a.fileId().equals(b.fileId()) && a.recordRef().equals(b.recordRef());
    }

    private static boolean usableLocation(Observation row) {
        return "LOCATION".equals(row.artifactType()) && locationTime(row) != null
                && locationTimestampStatus(row) == TimestampStatus.EXACT
                && bounded(row.latitude(), -90, 90) && bounded(row.longitude(), -180, 180)
                && bounded(row.accuracyMeters(), 0, 1000);
    }

    private static Instant locationTime(Observation row) {
        return row.locationTimestampStatus() == null ? row.eventTime() : row.locationTime();
    }

    private static TimestampStatus locationTimestampStatus(Observation row) {
        return row.locationTimestampStatus() == null ? row.timestampStatus() : row.locationTimestampStatus();
    }

    private static boolean bounded(Double value, double min, double max) {
        return value != null && value >= min && value <= max;
    }

    private record CallKey(long deviceId, Instant time, String source, String target, String application, String direction) {}

    private static CallKey callKey(Observation row) {
        if (!"CALL".equals(row.artifactType()) || row.eventTime() == null || row.timestampStatus() != TimestampStatus.EXACT
                || row.durationSeconds() == null || row.durationSeconds() < 0) return null;
        String direction = token(row.direction());
        if (!direction.equals("incoming") && !direction.equals("outgoing")) return null;
        String source = identifier(row.source());
        String target = identifier(row.target());
        if (source.isEmpty() || target.isEmpty() || source.equals(target)) return null;
        return new CallKey(row.deviceId(), row.eventTime(), source, target, token(row.application()), direction);
    }

    private static String token(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    private static String identifier(String value) {
        String original = token(value);
        return original.matches("\\+?[0-9 .()-]{5,40}") ? original.replaceAll("[ .()-]", "") : original;
    }

    private static Finding locationFinding(Observation a, Observation b, double separation, double seconds) {
        String explanation = String.format(Locale.ROOT,
                "The same handset has two location records at least %.0f m apart after allowing for recorded accuracy. "
                + "Their recorded times are %.3f seconds apart.", separation, seconds);
        return finding(Rule.LOCATION, a, b, explanation,
                locationCitation(a), locationCitation(b),
                "The handset may have been at the %s recorded position.",
                "Verify the raw location timestamp, provider and coordinates against an independent location record.",
                "One or both records may contain a stale fix, a clock error or an extraction error.",
                "Compare the original locations and timestamps with a trusted source or obtain a fresh extraction.");
    }

    private static Finding callFinding(Observation a, Observation b, CallKey call) {
        String application = call.application().isBlank() ? "application unspecified in both records" : call.application();
        String explanation = "The same handset has two " + call.direction() + " call records with matching participants and start time ("
                + application + "). They report " + a.durationSeconds() + " and " + b.durationSeconds() + " seconds.";
        return finding(Rule.CALL_DURATION, a, b, explanation,
                new Citation(a.id(), a.fileId(), a.recordRef(), a.eventTime(), callObservation(a)),
                new Citation(b.id(), b.fileId(), b.recordRef(), b.eventTime(), callObservation(b)),
                "The %s record may report the correct duration.",
                "Compare the original entry with carrier or application start and end timestamps.",
                "The extractors may measure different call phases, or the entries may describe separate calls.",
                "Check native call identifiers and determine whether each source includes ringing or only connected time.");
    }

    private static String callObservation(Observation row) {
        return row.source() + " → " + row.target() + " · " + row.durationSeconds() + " s";
    }

    private static Citation locationCitation(Observation row) {
        return new Citation(row.id(), row.fileId(), row.recordRef(), locationTime(row),
                String.format(Locale.ROOT, "%.6f, %.6f · ±%.1f m", row.latitude(), row.longitude(), row.accuracyMeters()));
    }

    private static Finding finding(Rule rule, Observation a, Observation b, String explanation, Citation first,
                                   Citation second, String favor, String verification, String alternative, String alternativeCheck) {
        List<Hypothesis> hypotheses = List.of(
                new Hypothesis(Choice.FIRST_RECORD, favor.formatted("first"), List.of(a.id()), List.of(b.id()), verification),
                new Hypothesis(Choice.SECOND_RECORD, favor.formatted("second"), List.of(b.id()), List.of(a.id()), verification),
                new Hypothesis(Choice.NEITHER_CONFIRMED, alternative, List.of(), List.of(a.id(), b.id()), alternativeCheck));
        String facts = rule + "|" + (rule == Rule.LOCATION ? List.of(a, b).stream()
                .map(row -> List.of(row.id(), row.fileId(), row.recordRef(), locationTime(row),
                        row.latitude(), row.longitude(), row.accuracyMeters()).toString()).toList()
                : List.of(a.id(), a.fileId(), a.recordRef(), a.durationSeconds(),
                        b.id(), b.fileId(), b.recordRef(), b.durationSeconds(), callKey(a)));
        return new Finding(hash(facts), rule, a.deviceId(), a.deviceName(), explanation, List.of(first, second), hypotheses);
    }

    private static String hash(String facts) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(facts.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
