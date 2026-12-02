package com.forensics.platform.service;

import com.forensics.platform.dto.GeoDtos.Analytics;
import com.forensics.platform.dto.GeoDtos.Cluster;
import com.forensics.platform.dto.GeoDtos.Clusters;
import com.forensics.platform.dto.GeoDtos.CoOccurrences;
import com.forensics.platform.dto.GeoDtos.DeviceMovement;
import com.forensics.platform.dto.GeoDtos.Filters;
import com.forensics.platform.dto.GeoDtos.Movement;
import com.forensics.platform.dto.GeoDtos.Point;
import com.forensics.platform.dto.GeoDtos.PointPage;
import com.forensics.platform.repository.GeoRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class GeoService {
    private static final int MAX_ANALYSIS_POINTS = 10_000;
    private static final Filters ALL_POINTS = new Filters(null, null, null, null, null);

    public static final int DEFAULT_GAP_MINUTES = 60;
    public static final int DEFAULT_RADIUS_METERS = 100;
    public static final int DEFAULT_MIN_OBSERVATIONS = 3;
    public static final int DEFAULT_MATCH_DISTANCE_METERS = 100;
    public static final int DEFAULT_MATCH_TIME_MINUTES = 15;

    private final GeoRepository repository;
    private final CaseAccessService caseAccessService;

    public GeoService(GeoRepository repository, CaseAccessService caseAccessService) {
        this.repository = repository;
        this.caseAccessService = caseAccessService;
    }

    public PointPage points(long caseId, Filters filters, int page, int size, Authentication authentication) {
        requireReadable(caseId, filters, authentication);
        validatePage(page, size);
        long count = repository.counts(caseId, filters).locations();
        List<Point> items = repository.points(caseId, filters, (long) page * size, size);
        return new PointPage(items, page, size, count, pages(count, size));
    }

    public Movement movement(long caseId, Filters filters, int gapMinutes, Authentication authentication) {
        requireReadable(caseId, filters, authentication);
        bounded("gapMinutes", gapMinutes, 1, 10_080);
        var input = load(caseId, filters);
        var movements = GeoAnalysis.movement(input.points(), gapMinutes);
        return new Movement(movements, totalDistance(movements), input.truncated());
    }

    public Clusters clusters(long caseId, Filters filters, double radiusMeters, int minObservations, int gapMinutes,
                             Authentication authentication) {
        requireReadable(caseId, filters, authentication);
        validateClustering(radiusMeters, minObservations, gapMinutes);
        var input = load(caseId, filters);
        var result = GeoAnalysis.clusters(input.points(), radiusMeters, minObservations, gapMinutes);
        return new Clusters(result, input.truncated());
    }

    public CoOccurrences coOccurrences(long caseId, Filters filters, double distanceMeters, int timeMinutes,
                                       int page, int size, Authentication authentication) {
        requireReadable(caseId, filters, authentication);
        validateCorrelation(distanceMeters, timeMinutes);
        validatePage(page, size);
        var input = load(caseId, filters);
        var matches = GeoAnalysis.coOccurrences(input.points(), distanceMeters, timeMinutes, (long) page * size, size);
        return new CoOccurrences(matches.items(), page, size, matches.total(), pages(matches.total(), size),
                input.truncated() || matches.truncated());
    }

    public Analytics analytics(long caseId, Filters filters, double radiusMeters, int minObservations, int gapMinutes,
                               double distanceMeters, int timeMinutes, Authentication authentication) {
        requireReadable(caseId, filters, authentication);
        validateClustering(radiusMeters, minObservations, gapMinutes);
        validateCorrelation(distanceMeters, timeMinutes);
        var counts = repository.counts(caseId, filters);
        var input = load(caseId, filters);
        var clusterCount = GeoAnalysis.clusters(input.points(), radiusMeters, minObservations, gapMinutes).size();
        var observedDistance = totalDistance(GeoAnalysis.movement(input.points(), gapMinutes));
        var matches = GeoAnalysis.coOccurrences(input.points(), distanceMeters, timeMinutes, 0, 0);
        return new Analytics(counts.locations(), counts.devices(), clusterCount, observedDistance, matches.total(),
                repository.bySource(caseId, filters), repository.byDay(caseId, filters),
                repository.artifactTypes(caseId, filters.deviceId()), input.truncated() || matches.truncated());
    }

    public record ReportGeoSummary(long locationCount, double totalDistanceMeters, List<Cluster> clusters,
                                   long potentialCoOccurrences, boolean analysisTruncated) {}

    public ReportGeoSummary reportSummary(long caseId, Collection<Long> evidenceIds, Authentication authentication) {
        requireReadable(caseId, ALL_POINTS, authentication);
        // Report selections can be larger than the database's JDBC parameter limit. The caller
        // already owns the selected records. Batch by ID, then restore chronological ordering in analysis.
        var ids = evidenceIds.stream().distinct().toList();
        var points = new ArrayList<Point>();
        long count = 0;
        for (int offset = 0; offset < ids.size(); offset += 1000) {
            var slice = ids.subList(offset, Math.min(offset + 1000, ids.size()));
            var batch = repository.points(caseId, ALL_POINTS, 0, slice.size(), slice);
            count += batch.size();
            int remaining = MAX_ANALYSIS_POINTS - points.size();
            points.addAll(batch.subList(0, Math.min(remaining, batch.size())));
        }
        var movements = GeoAnalysis.movement(points, DEFAULT_GAP_MINUTES);
        var clusters = GeoAnalysis.clusters(points, DEFAULT_RADIUS_METERS, DEFAULT_MIN_OBSERVATIONS, DEFAULT_GAP_MINUTES);
        var matches = GeoAnalysis.coOccurrences(points, DEFAULT_MATCH_DISTANCE_METERS, DEFAULT_MATCH_TIME_MINUTES, 0, 0);
        return new ReportGeoSummary(count, totalDistance(movements), clusters, matches.total(),
                count > MAX_ANALYSIS_POINTS || matches.truncated());
    }

    public void requireReadable(long caseId, Filters filters, Authentication authentication) {
        caseAccessService.requireViewable(caseId, authentication);
        if (filters.deviceId() != null) {
            if (filters.deviceId() < 1) {
                throw bad("A valid device ID is required");
            }
            if (!repository.hasDevice(caseId, filters.deviceId())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Device not found in case");
            }
        }
        if ((filters.search() != null && filters.search().length() > 200)
                || (filters.artifactType() != null && filters.artifactType().length() > 255)) {
            throw bad("Location search or artifact type exceeds its maximum length");
        }
        if (filters.startTime() != null && filters.endTime() != null && filters.startTime().isAfter(filters.endTime())) {
            throw bad("startTime must be before or equal to endTime");
        }
        validateDate(filters.startTime());
        validateDate(filters.endTime());
    }

    public long exportPoints(long caseId, Filters filters, Authentication authentication, OutputStream output) throws IOException {
        requireReadable(caseId, filters, authentication);
        var writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write("location_id,evidence_id,case_id,device_id,device_name,latitude,longitude,timestamp_utc,source,"
                + "accuracy_meters,artifact_type,title,location,source_file_id,source_record_ref,original_timestamp,"
                + "original_timezone,timestamp_status\r\n");
        long[] count = {0};
        try {
            repository.forEachPoint(caseId, filters, point -> {
                try {
                    writeRow(writer, point);
                    count[0]++;
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
        writer.flush();
        return count[0];
    }

    private void writeRow(BufferedWriter writer, Point point) throws IOException {
        Object[] fields = {point.id(), point.evidenceId(), point.caseId(), point.deviceId(), point.deviceName(),
                point.latitude(), point.longitude(), point.timestamp(), point.source(), point.accuracyMeters(),
                point.artifactType(), point.title(), point.location(), point.sourceFileId(), point.sourceRecordRef(),
                point.originalTimestamp(), point.originalTimezone(), point.timestampStatus()};
        for (int index = 0; index < fields.length; index++) {
            if (index > 0) {
                writer.write(',');
            }
            Object value = fields[index];
            if (value != null) {
                String text = value.toString();
                String trimmed = text.stripLeading();
                if (value instanceof String && ((!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0)
                        || (!text.isEmpty() && "\t\r\n".indexOf(text.charAt(0)) >= 0))) {
                    text = "'" + text;
                }
                writer.write('"');
                writer.write(text.replace("\"", "\"\""));
                writer.write('"');
            }
        }
        writer.write("\r\n");
    }

    private AnalysisInput load(long caseId, Filters filters) {
        List<Point> points = repository.points(caseId, filters, 0, MAX_ANALYSIS_POINTS + 1);
        boolean truncated = points.size() > MAX_ANALYSIS_POINTS;
        return new AnalysisInput(truncated ? points.subList(0, MAX_ANALYSIS_POINTS) : points, truncated);
    }

    private record AnalysisInput(List<Point> points, boolean truncated) {}

    private static double totalDistance(List<DeviceMovement> movements) {
        return movements.stream().mapToDouble(DeviceMovement::totalDistanceMeters).sum();
    }

    private static long pages(long count, int size) {
        return Math.ceilDiv(count, size);
    }

    private static void validateClustering(double radiusMeters, int minObservations, int gapMinutes) {
        bounded("radiusMeters", radiusMeters, 1, 50_000);
        bounded("minObservations", minObservations, 1, 500);
        bounded("gapMinutes", gapMinutes, 1, 10_080);
    }

    private static void validateCorrelation(double distanceMeters, int timeMinutes) {
        bounded("distanceMeters", distanceMeters, 1, 50_000);
        bounded("timeMinutes", timeMinutes, 1, 1_440);
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 500) {
            throw bad("page must be >= 0 and size between 1 and 500");
        }
    }

    private static void bounded(String name, double value, int minimum, int maximum) {
        if (!Double.isFinite(value) || value < minimum || value > maximum) {
            throw bad(name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static void validateDate(Instant time) {
        if (time != null && (time.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                || !time.isBefore(Instant.parse("+10000-01-01T00:00:00Z")))) {
            throw bad("Search timestamps must be between years 1 and 9999");
        }
    }

    private static ResponseStatusException bad(String description) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, description);
    }
}
