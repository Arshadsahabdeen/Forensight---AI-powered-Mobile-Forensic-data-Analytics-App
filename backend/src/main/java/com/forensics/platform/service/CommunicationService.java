package com.forensics.platform.service;

import com.forensics.platform.dto.CommunicationDtos.*;
import com.forensics.platform.repository.CommunicationAnomalyRepository;
import com.forensics.platform.repository.CommunicationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class CommunicationService {
    private static final int GRAPH_RECORDS = 50_000;
    private static final int BEHAVIOR_RECORDS = 100_000;
    private static final int DETECTION_RECORDS = 50_000;
    private static final Set<String> DIRECTIONS = Set.of("INCOMING", "OUTGOING", "MISSED", "UNKNOWN");
    private static final Set<String> TYPES = Set.of("CALL", "SMS", "WHATSAPP", "TELEGRAM", "EMAIL", "MESSAGE");

    private final CommunicationRepository repository;
    private final CommunicationAnomalyRepository anomalyRepository;
    private final TransactionTemplate transactions;
    private final RestClient analysisClient;

    public CommunicationService(CommunicationRepository repository, CommunicationAnomalyRepository anomalyRepository,
                                PlatformTransactionManager transactionManager, RestClient.Builder restClient,
                                @Value("${app.ai.service-url:http://localhost:8000}") String serviceUrl,
                                @Value("${app.ai.timeout-seconds:60}") long timeoutSeconds) {
        this.repository = repository;
        this.anomalyRepository = anomalyRepository;
        transactions = new TransactionTemplate(transactionManager);
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        analysisClient = restClient.baseUrl(serviceUrl).requestFactory(requestFactory).build();
    }

    public long count(long caseId) {
        return repository.count(caseId, Filter.all(), null, null);
    }

    @Transactional(readOnly = true)
    public ResultPage<CommunicationRecord> records(long caseId, Filter requested, Integer day, Integer hour, int page, int size) {
        range("dayOfWeek", day, 1, 7);
        range("hour", hour, 0, 23);
        pageLimits(page, size);
        Filter filter = clean(requested);
        long total = repository.count(caseId, filter, day, hour);
        return ResultPage.of((long) page * size >= total ? List.of() : repository.records(caseId, filter, day, hour, page, size),
                total, page, size);
    }

    @Transactional(readOnly = true)
    public Stats stats(long caseId, Filter filter) {
        return repository.stats(caseId, clean(filter));
    }

    public List<ContactCount> contacts(long caseId, Filter filter, int limit) {
        range("limit", limit, 1, 500);
        return repository.contacts(caseId, clean(filter), limit);
    }

    public List<HeatCell> heatmap(long caseId, Filter filter) {
        return repository.heatmap(caseId, clean(filter));
    }

    public Graph graph(long caseId, Filter filter, int maxNodes) {
        range("maxNodes", maxNodes, 10, 400);
        var rows = repository.graphRecords(caseId, clean(filter), GRAPH_RECORDS + 1);
        boolean truncated = rows.size() > GRAPH_RECORDS;
        return CorrelationEngine.communicationGraph(truncated ? rows.subList(0, GRAPH_RECORDS) : rows, maxNodes, truncated);
    }

    @Transactional(readOnly = true)
    public Behavior behavior(long caseId, Filter requested, int baselineDays, int recentDays) {
        range("baselineDays", baselineDays, 3, 365);
        range("recentDays", recentDays, 1, 90);
        Filter filter = clean(requested);
        Instant latest = repository.latestTimestamp(caseId, filter);
        if (latest == null) {
            return new Behavior(false, null, null, null, List.of());
        }
        Instant end = earlier(filter.to(), latest.truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS));
        Instant recent = end.minus(recentDays, ChronoUnit.DAYS);
        Instant baseline = later(filter.from(), recent.minus(baselineDays, ChronoUnit.DAYS));
        var rows = repository.analysisRecords(caseId, filter.window(baseline, end), BEHAVIOR_RECORDS + 1);
        requireWithinLimit(rows.size(), BEHAVIOR_RECORDS);
        return CommunicationBehavior.compare(rows, baseline, recent, end);
    }

    @Transactional(readOnly = true)
    public Incident incident(long caseId, Filter requested, Instant incident, int beforeHours, int afterHours) {
        instant("incident", incident);
        range("beforeHours", beforeHours, 1, 24 * 90);
        range("afterHours", afterHours, 1, 24 * 90);
        Filter filter = clean(requested);
        Instant start = incident.minus(beforeHours, ChronoUnit.HOURS);
        Instant end = incident.plus(afterHours, ChronoUnit.HOURS);
        Filter before = filter.window(later(filter.from(), start), earlier(filter.to(), incident));
        Filter after = filter.window(later(filter.from(), incident), earlier(filter.to(), end));
        Filter whole = filter.window(later(filter.from(), start), earlier(filter.to(), end));
        return new Incident(incident, repository.stats(caseId, before), repository.stats(caseId, after),
                repository.newContacts(caseId, before, after), anomalyRepository.page(caseId, whole, 0, 100, false).content(),
                repository.deviceComparison(caseId, whole, incident), repository.evidenceIds(caseId, whole, 100));
    }

    @Transactional(readOnly = true)
    public ResultPage<Anomaly> anomalies(long caseId, Filter filter, int page, int size, boolean reviewedOnly) {
        pageLimits(page, size);
        return anomalyRepository.page(caseId, clean(filter), page, size, reviewedOnly);
    }

    public Detection detect(long caseId, Filter requested, double sensitivity, int baselineDays) {
        if (!Double.isFinite(sensitivity) || sensitivity < 0.01 || sensitivity > 0.5) {
            throw badRequest("sensitivity must be between 0.01 and 0.5");
        }
        range("baselineDays", baselineDays, 5, 365);
        List<AnalysisRecord> records = repository.analysisRecords(caseId, clean(requested), DETECTION_RECORDS + 1);
        requireWithinLimit(records.size(), DETECTION_RECORDS);
        if (records.isEmpty()) {
            return new Detection("INSUFFICIENT_DATA", false, List.of());
        }
        Map<String, String> aliases = new HashMap<>();
        var features = records.stream().map(row -> new AnalysisRecord(row.evidenceId(), row.deviceId(), row.timestamp(),
                row.direction(), row.contact() == null ? null : aliases.computeIfAbsent(row.contact(), ignored -> "contact-" + aliases.size()),
                row.application(), row.durationSeconds(), row.type())).toList();
        AnalysisResult result;
        try {
            result = analysisClient.post().uri("/v1/communication/anomalies").contentType(MediaType.APPLICATION_JSON)
                    .body(new AnalysisRequest(features, sensitivity, baselineDays)).retrieve().body(AnalysisResult.class);
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The communication anomaly service is unavailable");
        }
        if (result == null || result.method() == null || result.method().isBlank() || result.method().length() > 100
                || result.anomalies() == null || result.anomalies().size() > 1000) {
            throw invalidAnalysis();
        }
        if (result.anomalies().isEmpty()) {
            return new Detection(result.method(), result.sufficientData(), List.of());
        }
        Map<Long, AnalysisRecord> selected = records.stream()
                .collect(Collectors.toMap(AnalysisRecord::evidenceId, Function.identity()));
        return transactions.execute(status -> {
            List<Anomaly> persisted = new ArrayList<>();
            for (AnalysisAnomaly finding : result.anomalies()) {
                List<Long> references = validateFinding(finding, selected);
                persisted.add(anomalyRepository.persist(caseId, finding, result.method(), fingerprint(finding, references), references));
            }
            return new Detection(result.method(), result.sufficientData(), persisted.stream().distinct().toList());
        });
    }

    @Transactional
    public Anomaly review(long caseId, long id, ReviewRequest request, String actor) {
        if (request.status() == null) {
            throw badRequest("A review status is required");
        }
        String notes = text("notes", request.notes(), 4000);
        return anomalyRepository.review(caseId, id, new ReviewRequest(request.status(), notes), actor, Instant.now());
    }

    @Transactional(readOnly = true)
    public List<Review> reviews(long caseId, long id) {
        return anomalyRepository.reviews(caseId, id);
    }

    @Transactional(readOnly = true)
    public void export(long caseId, Filter requested, Integer day, Integer hour, OutputStream output) throws IOException {
        var writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
        writer.write("Evidence ID,Device ID,Device,Timestamp UTC,Type,Direction,Application,Sender,Receiver,Contact,Duration seconds,Original reference,Source file ID,Content\r\n");
        try {
            repository.streamRecords(caseId, clean(requested), day, hour, record -> {
                try {
                    writer.write(csv(record.evidenceId(), record.deviceId(), record.deviceName(), record.timestamp(),
                            record.type(), record.direction(), record.application(), record.sender(), record.receiver(),
                            record.contact(), record.durationSeconds(), record.originalReference(), record.sourceFileId(), record.content()));
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
        writer.flush();
    }

    public Filter validateExport(Filter filter, Integer day, Integer hour) {
        range("dayOfWeek", day, 1, 7);
        range("hour", hour, 0, 23);
        return clean(filter);
    }

    private Filter clean(Filter filter) {
        if (filter.deviceId() != null && filter.deviceId() < 1) {
            throw badRequest("A valid device ID is required");
        }
        instant("from", filter.from());
        instant("to", filter.to());
        if (filter.from() != null && filter.to() != null && !filter.from().isBefore(filter.to())) {
            throw badRequest("from must be earlier than to");
        }
        String direction = upper(text("direction", filter.direction(), 30));
        String type = upper(text("type", filter.type(), 30));
        if (direction != null && !DIRECTIONS.contains(direction)) {
            throw badRequest("Invalid communication direction");
        }
        if (type != null && !TYPES.contains(type)) {
            throw badRequest("Invalid communication type");
        }
        String contact = text("contact", filter.contact(), 255);
        if (contact != null) {
            contact = contact.matches("[+0-9(). -]*[0-9][+0-9(). -]*")
                    ? contact.replaceAll("[^+0-9]", "") : contact.toLowerCase(Locale.ROOT);
        }
        return new Filter(filter.deviceId(), filter.from(), filter.to(), contact, direction,
                upper(text("application", filter.application(), 120)), type, text("search", filter.search(), 255));
    }

    static String csv(Object... values) {
        return Arrays.stream(values).map(value -> {
            String cell = value == null ? "" : value.toString();
            String trimmed = cell.stripLeading();
            if (value instanceof String && (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0
                    || !cell.isEmpty() && "\t\r\n".indexOf(cell.charAt(0)) >= 0)) {
                cell = "'" + cell;
            }
            return "\"" + cell.replace("\"", "\"\"") + "\"";
        }).collect(Collectors.joining(",", "", "\r\n"));
    }

    private static List<Long> validateFinding(AnalysisAnomaly finding, Map<Long, AnalysisRecord> records) {
        if (finding == null || finding.type() == null || finding.type().isBlank() || finding.type().length() > 100
                || finding.windowStart() == null || finding.windowEnd() == null
                || !finding.windowStart().isBefore(finding.windowEnd()) || !Double.isFinite(finding.score())
                || finding.score() < 0 || finding.score() > 1 || !Double.isFinite(finding.observedValue())
                || !Double.isFinite(finding.expectedBaseline()) || finding.explanation() == null
                || finding.explanation().isBlank() || finding.explanation().length() > 4000 || finding.evidenceIds() == null
                || finding.evidenceIds().size() > 100 || records.values().stream().noneMatch(row -> row.deviceId() == finding.deviceId())) {
            throw invalidAnalysis();
        }
        for (Long id : finding.evidenceIds()) {
            AnalysisRecord reference = records.get(id);
            if (reference == null || reference.deviceId() != finding.deviceId()) {
                throw invalidAnalysis();
            }
        }
        return finding.evidenceIds().stream().distinct().sorted().toList();
    }

    private static String fingerprint(AnalysisAnomaly finding, List<Long> references) {
        try {
            String key = String.join("\n", Long.toString(finding.deviceId()), finding.type(), finding.windowStart().toString(),
                    finding.windowEnd().toString(), Double.toString(finding.observedValue()),
                    Double.toString(finding.expectedBaseline()), references.toString());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void pageLimits(int page, int size) {
        range("page", page, 0, Integer.MAX_VALUE);
        range("size", size, 1, 200);
    }

    private static void range(String name, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw badRequest(name + " must be between " + min + " and " + max);
        }
    }

    private static void instant(String name, Instant value) {
        if (value != null && (value.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                || !value.isBefore(Instant.parse("9999-01-01T00:00:00Z")))) {
            throw badRequest(name + " lies outside the supported timestamp range");
        }
    }

    private static String text(String name, String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.length() > max || stripped.indexOf('\0') >= 0) {
            throw badRequest("Invalid " + name);
        }
        return stripped;
    }

    private static String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static Instant earlier(Instant candidate, Instant bound) {
        return candidate != null && candidate.isBefore(bound) ? candidate : bound;
    }

    private static Instant later(Instant candidate, Instant bound) {
        return candidate != null && candidate.isAfter(bound) ? candidate : bound;
    }

    private static void requireWithinLimit(int actual, int max) {
        if (actual > max) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Narrow the date range or select a device. This analysis supports up to " + max + " timestamped records.");
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException invalidAnalysis() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The communication anomaly service returned invalid results");
    }
}

