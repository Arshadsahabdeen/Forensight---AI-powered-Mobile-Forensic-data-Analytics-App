package com.forensics.platform.service;

import com.forensics.platform.dto.GeoDtos.Point;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class GeoAnalysisTest {
    @Test
    void movementUsesChronologicalRecordedPointsAndMarksGaps() {
        Point a = point(1, 1, 0, 179.999, "2026-01-01T00:00:00Z");
        Point b = point(2, 1, 0, -179.999, "2026-01-01T02:00:00Z");
        Point missing = point(3, 1, 0, 0, null);
        var summary = GeoAnalysis.movement(List.of(b, a, missing), 60);

        assertThat(summary).hasSize(1);
        var device = summary.getFirst();
        assertThat(device.observations()).containsExactly(a, b);
        assertThat(device.totalDistanceMeters()).isCloseTo(222.39, within(0.05));
        assertThat(device.segments().getFirst().elapsedSeconds()).isEqualTo(7200);
        assertThat(device.segments().getFirst().gap()).isTrue();
    }

    @Test
    void clustersKeepDeviceEvidenceAndExcludeTimeOutsideObservedVisits() {
        Point first = point(1, 1, 0, 0, "2026-01-01T00:00:00Z");
        Point second = point(2, 1, 0, 0.00001, "2026-01-01T00:05:00Z");
        Point away = point(3, 1, 0, 1, "2026-01-01T00:10:00Z");
        Point returnVisit = point(4, 1, 0, 0, "2026-01-01T00:14:00Z");
        Point otherDevice = point(5, 2, 0, 0, "2026-01-01T00:05:00Z");
        var result = GeoAnalysis.clusters(List.of(first, second, away, returnVisit, otherDevice), 100, 3, 60);

        assertThat(result).hasSize(1);
        var cluster = result.getFirst();
        assertThat(cluster.evidenceIds()).containsExactly(1L, 2L, 4L);
        assertThat(cluster.visitCount()).isEqualTo(2);
        assertThat(cluster.observedDwellSeconds()).isEqualTo(300);
        assertThat(cluster.visits()).extracting("firstEvidenceId").containsExactly(1L, 4L);
        assertThat(cluster.visits()).extracting("lastEvidenceId").containsExactly(2L, 4L);
    }

    @Test
    void coOccurrencesMatchAcrossAntimeridianAndApplyBothThresholds() {
        Point first = point(1, 1, 1, 179.9999, "2026-01-01T00:00:00Z");
        Point match = point(2, 2, 1, -179.9999, "2026-01-01T00:15:00Z");
        Point late = point(3, 2, 1, -179.9999, "2026-01-01T00:15:01Z");
        Point far = point(4, 2, 1, 179.99, "2026-01-01T00:10:00Z");
        var result = GeoAnalysis.coOccurrences(List.of(match, first, late, far), 100, 15, 0, 1);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items().getFirst().first()).isEqualTo(first);
        assertThat(result.items().getFirst().second()).isEqualTo(match);
        assertThat(result.items().getFirst().timeDifferenceSeconds()).isEqualTo(900);
        assertThat(result.items().getFirst().distanceMeters()).isCloseTo(22.24, within(0.05));
    }

    @Test
    void dateOnlyLocationRemainsSpatialEvidenceWithoutTimedMatches() {
        Point dateOnly = new Point(1, 1, 1, 1, "Device 1", 0, 0, Instant.EPOCH, null, null,
                "Location", null, null, null, null, "1970-01-01", null, "DATE_ONLY");
        Point second = point(2, 2, 0, 0, "1970-01-01T00:00:00Z");

        assertThat(GeoAnalysis.coOccurrences(List.of(dateOnly, second), 100, 15, 0, 1).total()).isZero();
        assertThat(GeoAnalysis.movement(List.of(dateOnly, second), 60)).extracting("deviceId").containsExactly(2L);
        assertThat(GeoAnalysis.clusters(List.of(dateOnly, second), 100, 1, 60)).hasSize(2);
    }

    @Test
    void aCorePointConnectsBordersAndChainsBeyondTheInitialRadius() {
        var points = IntStream.range(0, 4)
                .mapToObj(index -> point(index + 1L, 1, 0, index * 0.00085, "2026-01-01T00:00:00Z")).toList();
        var clusters = GeoAnalysis.clusters(points, 100, 3, 60);

        assertThat(clusters).hasSize(1);
        assertThat(clusters.getFirst().evidenceIds()).containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void denseCorrelationBoundsComparisonsAndMaterializesOnlyTheRequestedPage() {
        var points = IntStream.range(0, 4100)
                .mapToObj(index -> point(index + 1L, index % 2 + 1, 12.97, 77.59, "2026-01-01T00:00:00Z")).toList();
        var result = GeoAnalysis.coOccurrences(points, 100, 15, 0, 2);

        assertThat(result.truncated()).isTrue();
        assertThat(result.total()).isEqualTo(4_000_000);
        assertThat(result.items()).hasSize(2);
        assertThat(result.items()).allMatch(match -> match.first().deviceId() != match.second().deviceId());
    }

    private Point point(long id, long device, double lat, double lon, String timestamp) {
        return new Point(id, id, 1, device, "Device " + device, lat, lon,
                timestamp == null ? null : Instant.parse(timestamp), null, null, "Location",
                null, null, null, null, null, null, timestamp == null ? "MISSING" : "EXACT");
    }
}
