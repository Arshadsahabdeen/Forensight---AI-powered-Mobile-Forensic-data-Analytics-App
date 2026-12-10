package com.forensics.platform.service;

import com.forensics.platform.dto.ContradictionDtos.Observation;
import com.forensics.platform.entity.TimestampStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static com.forensics.platform.entity.TimestampStatus.ASSUMED_UTC;
import static com.forensics.platform.entity.TimestampStatus.EXACT;
import static org.assertj.core.api.Assertions.assertThat;

class ContradictionEngineTest {
    private static final Instant TIME = Instant.parse("2026-11-20T13:12:00Z");

    @Test
    void locationChecksAccuracyTimingAndDeviceBoundaries() {
        Observation original = location(1, 51, "LOCATION", TIME, EXACT, 11.02, 10.0);
        assertThat(scan(original, location(2, 51, "LOCATION", TIME, EXACT, 11.30, 10.0)).findings()).hasSize(1);
        assertThat(scan(original, location(2, 52, "LOCATION", TIME, EXACT, 11.30, 10.0)).findings()).isEmpty();
        assertThat(scan(original, location(2, 51, "LOCATION", TIME, ASSUMED_UTC, 11.30, 10.0)).findings()).isEmpty();
        assertThat(scan(original, location(2, 51, "WIFI", TIME, EXACT, 11.30, 10.0)).findings()).isEmpty();
        assertThat(scan(original, location(2, 51, "LOCATION", TIME, EXACT, 11.025, 500.0)).findings()).isEmpty();
        assertThat(scan(original, location(2, 51, "LOCATION", TIME, EXACT, 11.30, null)).findings()).isEmpty();
        assertThat(scan(original, location(2, 51, "LOCATION", TIME.plusSeconds(301), EXACT, 11.30, 10.0))
                .findings()).isEmpty();
    }

    @Test
    void callChecksMatchingStartParticipantsApplicationAndTolerance() {
        Observation original = call(1, "1", TIME, "Phone", "outgoing", "+1 (202) 555-0101", 20);
        assertThat(scan(original, call(2, "2", TIME, "phone", "outgoing", "+12025550101", 40)).findings()).hasSize(1);
        assertThat(scan(original, call(2, "1", TIME, "Phone", "outgoing", "+12025550101", 40)).findings()).isEmpty();
        assertThat(scan(original, call(2, "2", TIME, "Phone", "outgoing", "+12025550101", 25)).findings()).isEmpty();
        assertThat(scan(original, call(2, "2", TIME.plusSeconds(1), "Phone", "outgoing", "+12025550101", 40))
                .findings()).isEmpty();
        assertThat(scan(original, call(2, "2", TIME, "Signal", "outgoing", "+12025550101", 40)).findings()).isEmpty();
        assertThat(scan(original, call(2, "2", TIME, "Phone", "incoming", "+12025550101", 40)).findings()).isEmpty();
        assertThat(scan(original, call(2, "2", TIME, "Phone", "outgoing", "+12025550109", 40)).findings()).isEmpty();
    }

    @Test
    void reportsTruncatedCoverageAndInvalidatesKeysWhenEvidenceFactsChange() {
        var rows = IntStream.rangeClosed(1, ContradictionEngine.RECORD_LIMIT + 1)
                .mapToObj(id -> location(id, 51, "LOCATION", TIME, ASSUMED_UTC, 11.02, 10.0)).toList();
        assertThat(ContradictionEngine.scan(rows).recordLimitReached()).isTrue();
        assertThat(ContradictionEngine.scan(rows).scannedRecords()).isEqualTo(ContradictionEngine.RECORD_LIMIT);
        var manyConflicts = IntStream.rangeClosed(1, 110)
                .mapToObj(id -> call(id, String.valueOf(id), TIME, "Phone", "outgoing", "+12025550101", id * 7L)).toList();
        assertThat(ContradictionEngine.scan(manyConflicts).findingLimitReached()).isTrue();
        assertThat(ContradictionEngine.scan(manyConflicts).findings()).hasSize(ContradictionEngine.FINDING_LIMIT);
        Observation original = call(2, "2", TIME, "Phone", "outgoing", "+12025550101", 20);
        String key = scan(original, call(1, "1", TIME, "Phone", "outgoing", "+12025550101", 40)).findings().getFirst().key();
        assertThat(scan(original, call(1, "1", TIME, "Phone", "outgoing", "+12025550101", 41)).findings().getFirst().key())
                .isNotEqualTo(key);
    }

    private static com.forensics.platform.dto.ContradictionDtos.Scan scan(Observation first, Observation second) {
        return ContradictionEngine.scan(List.of(first, second).reversed());
    }

    private static Observation location(long id, long device, String type, Instant time, TimestampStatus status,
                                        double latitude, Double accuracy) {
        return new Observation(id, device, "Handset", type, 71L, String.valueOf(id), time, status,
                null, null, latitude, 76.98, accuracy, null, null, null, null, null);
    }

    private static Observation call(long id, String ref, Instant time, String app, String direction, String number, long duration) {
        return new Observation(id, 51L, "Handset", "CALL", 71L, ref, time, EXACT, null, null,
                null, null, null, number, "+12025550102", app, direction, duration);
    }
}
