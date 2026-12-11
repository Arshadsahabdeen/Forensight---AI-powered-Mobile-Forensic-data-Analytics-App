package com.forensics.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forensics.platform.dto.AIAnalysisResponse;
import com.forensics.platform.dto.AIAnalysisResponse.Citation;
import com.forensics.platform.dto.AIAnalysisResponse.EntityMention;
import com.forensics.platform.dto.AIAnalysisResponse.Statement;
import com.forensics.platform.dto.CaseAnalysisResponse;
import com.forensics.platform.dto.GeoDtos.Filters;
import com.forensics.platform.dto.GeoDtos.Point;
import com.forensics.platform.entity.Evidence;
import com.forensics.platform.entity.TimestampStatus;
import com.forensics.platform.repository.EvidenceRepository;
import com.forensics.platform.repository.GeoRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Evidence-grounded assistant. The backend selects case-scoped records, sends only those records to the
 * AI service, and validates the response: statements, citations and entities that reference records not
 * supplied (or entities not present in the cited records) are removed and counted. When the AI service is
 * unreachable a clearly labelled keyword fallback is returned instead of pretending analysis succeeded.
 *
 * <p>Evidence content is never logged.</p>
 */
@Service
public class AIAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AIAnalysisService.class);

    public static final String DISCLAIMER = "Generated from the cited evidence records only. Statements marked INFERENCE and any "
            + "AI-generated answer text are interpretations that an investigator must verify against the source records. "
            + "Nothing here establishes identity, intent or wrongdoing.";

    private static final Set<String> STOPWORDS = Set.of(
            "a", "an", "the", "and", "or", "of", "to", "in", "on", "at", "for", "with", "by", "from", "is", "are", "was", "were",
            "be", "been", "it", "this", "that", "these", "those", "what", "which", "who", "whom", "when", "where", "why", "how",
            "did", "do", "does", "any", "all", "show", "find", "list", "me", "about", "there", "their", "they", "them", "has",
            "have", "had", "can", "could", "should", "would", "between", "messages", "records", "evidence", "please");

    private static final Pattern FOLLOW_UP = Pattern.compile(
            "^(?:why|how so|tell me more|what else|(?:who|where|when|how|what) (?:was|were|is|are|did|does) (?:it|that|this|they|those|he|she))\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BRACKET_CITATION = Pattern.compile("\\[(\\d{1,12})]");
    private static final Pattern IDENTIFIER_QUERY = Pattern.compile(
            "(?:\\b\\d{7,}\\b|\\+\\d[\\d ().-]{6,}\\d|[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}|\\b[\\w-]+\\.(?:ufdr|xml|zip|jpg|png|mp4|pdf)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final int SEMANTIC_SCAN_LIMIT = 1500;
    private static final int SEMANTIC_BATCH_SIZE = 500;
    private static final int SEMANTIC_RESULT_LIMIT = 12;
    private static final int PROXIMITY_WINDOW_MINUTES = 15;
    private static final int PROXIMITY_DISTANCE_METERS = 100;
    private static final int PROXIMITY_POINT_LIMIT = 2000;
    private static final DateTimeFormatter PROXIMITY_TIME = DateTimeFormatter
            .ofPattern("d MMM uuuu 'at' HH:mm:ss 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final Pattern PROXIMITY_QUERY = Pattern.compile(
            "\\b(?:near(?:by)?|close|co[- ]?occurr\\w*|proximity)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CALL_REFERENCE = Pattern.compile(
            "\\bcall(?:\\s+(?:record|evidence))?\\s+#?(\\d{1,18})\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern RECORD_ID = Pattern.compile(
            "\\b(?:evidence(?:\\s+(?:item|record))?|record|artifact)\\s+(?:(?:id|number|no\\.)\\s*)?[:#]?\\s*([0-9]{1,18})\\b"
                    + "|(?<![\\w#])#([0-9]{1,18})\\b",
            Pattern.CASE_INSENSITIVE);

    private final CaseAnalysisService caseAnalysis;
    private final EvidenceRepository evidenceRepository;
    private final GeoRepository locations;
    private final CaseAccessService caseAccessService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String serviceUrl;
    private final Duration timeout;
    private final int defaultMaxRecords;
    private final boolean geminiCopilot;

    public AIAnalysisService(EvidenceRepository evidenceRepository, CaseAccessService caseAccessService, AuditService auditService,
                             ObjectMapper objectMapper, CaseAnalysisService caseAnalysis, GeoRepository locations,
                             @Value("${app.ai.service-url:http://localhost:8000}") String serviceUrl,
                             @Value("${app.ai.timeout-seconds:60}") long timeoutSeconds,
                             @Value("${app.ai.max-records:150}") int defaultMaxRecords,
                             @Value("${app.ai.gemini-copilot:false}") boolean geminiCopilot) {
        this.evidenceRepository = evidenceRepository;
        this.locations = locations;
        this.caseAnalysis = caseAnalysis;
        this.caseAccessService = caseAccessService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.serviceUrl = serviceUrl.endsWith("/") ? serviceUrl.substring(0, serviceUrl.length() - 1) : serviceUrl;
        this.timeout = Duration.ofSeconds(Math.max(5, timeoutSeconds));
        this.defaultMaxRecords = defaultMaxRecords;
        this.geminiCopilot = geminiCopilot;
        this.httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    }

    // Not transactional: the AI call can be slow and must not hold a database connection.
    // findAllForCase fetch-joins everything the payload needs.
    public AIAnalysisResponse assist(Long caseId, AIAnalysisResponse.Request request, Authentication authentication) {
        return assist(caseId, request, authentication, false, List.of());
    }

    public AIAnalysisResponse askCopilot(Long caseId, String question, List<String> previousQuestions,
                                         Authentication authentication) {
        return assist(caseId, new AIAnalysisResponse.Request(AIAnalysisResponse.Task.ASK, question, null, null),
                authentication, true, previousQuestions == null ? List.of() : previousQuestions);
    }

    private AIAnalysisResponse assist(Long caseId, AIAnalysisResponse.Request request, Authentication authentication,
                                      boolean localOnly, List<String> previousQuestions) {
        caseAccessService.requireViewable(caseId, authentication);
        String question = request.question() == null ? "" : request.question().trim();
        if ((request.task() == AIAnalysisResponse.Task.SEARCH || request.task() == AIAnalysisResponse.Task.ASK) && question.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A question or search text is required for this task");
        }
        int maxRecords = request.maxRecords() == null ? defaultMaxRecords : request.maxRecords();

        String retrievalQuestion = localOnly && FOLLOW_UP.matcher(question).find()
                ? previousQuestions.stream().filter(prior -> !FOLLOW_UP.matcher(prior).find()).findFirst().orElse(question)
                : question;
        var call = CALL_REFERENCE.matcher(retrievalQuestion);
        if (localOnly && PROXIMITY_QUERY.matcher(retrievalQuestion).find() && call.find()) {
            long callId = Long.parseLong(call.group(1));
            if (!call.find()) {
                var response = answerCallProximity(caseId, callId);
                auditQuery(caseId, question, response, authentication);
                return response;
            }
        }
        var sections = request.task() == AIAnalysisResponse.Task.ASK && request.deviceId() == null
                ? overviewSections(retrievalQuestion) : List.<String>of();
        if (!sections.isEmpty()) {
            var response = answerFromOverview(caseAnalysis.analyze(caseId, authentication), sections, localOnly);
            if (localOnly && geminiCopilot) response = converse(question, previousQuestions, response);
            auditQuery(caseId, question, response, authentication);
            return response;
        }

        List<Evidence> all = evidenceRepository.findAllForCase(caseId).stream()
                .filter(e -> request.deviceId() == null || Objects.equals(e.getDevice().getId(), request.deviceId()))
                .toList();
        List<Evidence> selected = select(all, retrievalQuestion, request.task(), maxRecords);
        List<Long> semanticIds = List.of();
        String semanticLimitation = null;
        if (localOnly && !terms(retrievalQuestion).isEmpty()
                && !RECORD_ID.matcher(retrievalQuestion).find() && !IDENTIFIER_QUERY.matcher(retrievalQuestion).find()) {
            var matches = semanticMatches(all, selected, retrievalQuestion);
            semanticIds = matches.ids();
            semanticLimitation = matches.limitation();
            if (!semanticIds.isEmpty()) {
                var combined = new LinkedHashMap<Long, Evidence>();
                selected.forEach(record -> combined.put(record.getId(), record));
                var matchedIds = new HashSet<>(semanticIds);
                all.stream().filter(record -> matchedIds.contains(record.getId()))
                        .forEach(record -> combined.putIfAbsent(record.getId(), record));
                selected = List.copyOf(combined.values());
            }
        }

        AIAnalysisResponse response;
        if (selected.isEmpty()) {
            response = new AIAnalysisResponse(request.task().name(), "none", null, "NO_EVIDENCE",
                    all.isEmpty() ? "This case has no evidence records yet. Import an extraction file first."
                            : "No evidence records matched the question, so no answer was generated.",
                    false, List.of(), List.of(), List.of(),
                    List.of("The assistant only answers from matching evidence records; it does not guess."),
                    DISCLAIMER, 0, all.size(), 0, Instant.now());
        } else {
            response = callAiService(request.task(), retrievalQuestion, selected, all.size(), localOnly, semanticIds);
        }
        if (semanticLimitation != null) {
            var limitations = new ArrayList<>(response.limitations());
            limitations.add(semanticLimitation);
            response = new AIAnalysisResponse(response.task(), response.engine(), response.model(), response.status(),
                    response.answer(), response.answerIsAiGenerated(), response.statements(), response.citations(),
                    response.entities(), List.copyOf(limitations), response.disclaimer(), response.evidenceConsidered(),
                    response.evidenceAvailable(), response.droppedUngroundedItems(), response.generatedAt());
        }

        if (localOnly && geminiCopilot) response = converse(question, previousQuestions, response);
        auditQuery(caseId, question, response, authentication);
        return response;
    }

    private AIAnalysisResponse answerCallProximity(long caseId, long callId) {
        var anchor = evidenceRepository.findByIdAndDeviceInvestigationCaseId(callId, caseId)
                .filter(record -> "CALL".equals(EvidenceCategories.normalizeType(record.getArtifactType())));
        if (anchor.isEmpty()) {
            return proximityResponse("Call #" + callId + " was not found in this case.", List.of(), List.of(), List.of(), 0);
        }
        var record = anchor.get();
        var citations = new LinkedHashMap<Long, Citation>();
        citations.put(callId, citation(record, "Call used to choose the search window"));
        if (record.getEventTime() == null || record.getTimestampStatus() != TimestampStatus.EXACT) {
            return proximityResponse("This call has no exact timestamp for a location comparison.", List.of(),
                    List.copyOf(citations.values()), List.of(), 0);
        }
        var time = record.getEventTime();
        var window = Duration.ofMinutes(PROXIMITY_WINDOW_MINUTES);
        var points = locations.points(caseId, new Filters(null, null, time.minus(window), time.plus(window), null),
                0, PROXIMITY_POINT_LIMIT + 1);
        var exact = points.stream().limit(PROXIMITY_POINT_LIMIT).filter(point -> "EXACT".equals(point.timestampStatus())).toList();
        var matches = GeoAnalysis.coOccurrences(exact, PROXIMITY_DISTANCE_METERS, PROXIMITY_WINDOW_MINUTES, 0, 3);
        var statements = new ArrayList<Statement>();
        for (var pair : matches.items()) {
            Point first = pair.first();
            Point second = pair.second();
            String detail = String.format(Locale.ROOT, "%s and %s recorded locations %.0f m and %d sec apart.",
                    first.deviceName(), second.deviceName(), pair.distanceMeters(), pair.timeDifferenceSeconds());
            statements.add(new Statement(detail, "AGGREGATE", java.util.stream.Stream.of(callId, first.evidenceId(),
                    second.evidenceId()).distinct().toList()));
            for (Point point : List.of(first, second)) {
                citations.putIfAbsent(point.evidenceId(), new Citation(point.evidenceId(), "Recorded device location",
                        point.title(), point.artifactType(), point.timestamp(), point.deviceName()));
            }
        }
        boolean incomplete = points.size() > PROXIMITY_POINT_LIMIT || matches.truncated();
        var limitations = new ArrayList<>(List.of("Compared exact device timestamps within 15 minutes on either side of "
                + "the call, using a 100 m distance and 15 minute separation threshold. Locations are tied to devices."));
        if (incomplete) limitations.add("This search reached its analysis limit. Additional matches may exist.");
        String answer;
        if (!statements.isEmpty()) answer = "Nearby device locations were recorded around the call on "
                + PROXIMITY_TIME.format(time) + ".";
        else if (exact.stream().map(Point::deviceId).distinct().limit(2).count() < 2)
            answer = "The search found exact location timestamps for fewer than two case devices around this call.";
        else answer = "No nearby device locations met the search thresholds around this call.";
        return proximityResponse(answer, statements, List.copyOf(citations.values()), limitations, exact.size());
    }

    private static AIAnalysisResponse proximityResponse(String answer, List<Statement> statements, List<Citation> citations,
                                                        List<String> limitations, int locationsChecked) {
        int checked = locationsChecked + (citations.isEmpty() ? 0 : 1);
        return new AIAnalysisResponse("ASK", "case-analysis", null, statements.isEmpty() ? "NO_EVIDENCE" : "COMPLETED",
                answer, false, statements, citations, List.of(), limitations, DISCLAIMER, checked, checked, 0, Instant.now());
    }

    private AIAnalysisResponse converse(String question, List<String> previousQuestions, AIAnalysisResponse local) {
        var observations = local.statements().stream().filter(statement -> !statement.evidenceIds().isEmpty())
                .distinct().limit(5).toList();
        boolean greeting = question.toLowerCase(Locale.ROOT).matches("(hi|hello|hey|help|what can you do)[.!? ]*");
        if (observations.isEmpty() && !greeting) return local;
        try {
            var request = HttpRequest.newBuilder(URI.create(serviceUrl + "/v1/copilot"))
                    .timeout(timeout.compareTo(Duration.ofSeconds(25)) < 0 ? timeout : Duration.ofSeconds(25))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                            "question", question, "previousQuestions", previousQuestions,
                            "observations", observations.stream().map(Statement::text).toList()))))
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return local;
            var result = objectMapper.readTree(response.body());
            if (!"GEMINI".equals(result.path("status").asText())) return local;

            var points = new ArrayList<Statement>();
            for (JsonNode point : result.path("points")) {
                var refs = new LinkedHashSet<Long>();
                for (JsonNode ref : point.path("refs")) {
                    if (!ref.isInt() || ref.intValue() < 1 || ref.intValue() > observations.size()) return local;
                    refs.addAll(observations.get(ref.intValue() - 1).evidenceIds());
                }
                String detail = point.path("text").asText().strip();
                if (detail.isBlank() || (!observations.isEmpty() && refs.isEmpty())) return local;
                points.add(new Statement(detail, "INFERENCE", List.copyOf(refs)));
            }
            if (points.isEmpty()) return local;
            var cited = points.stream().flatMap(point -> point.evidenceIds().stream()).collect(Collectors.toSet());
            return new AIAnalysisResponse(local.task(), "gemini", "gemini-3.1-flash-lite", "COMPLETED",
                    points.stream().map(Statement::text).collect(Collectors.joining("\n\n")), true,
                    List.copyOf(points), local.citations().stream().filter(citation -> cited.contains(citation.evidenceId())).toList(),
                    List.of(), local.limitations(), DISCLAIMER, local.evidenceConsidered(), local.evidenceAvailable(),
                    local.droppedUngroundedItems(), Instant.now());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return local;
        } catch (java.io.IOException unavailable) {
            return local;
        }
    }

    private void auditQuery(long caseId, String question, AIAnalysisResponse response, Authentication authentication) {
        auditService.record(new AuditService.Entry(null, authentication.getName(), "AI_ASSISTANT_QUERY",
                "Assistant task " + response.task() + " using engine '" + response.engine() + "' over " + response.evidenceConsidered()
                        + " record(s); status " + response.status() + "; question length " + question.length() + " chars",
                true, caseId, "CASE", String.valueOf(caseId), null));
    }

    static List<String> overviewSections(String question) {
        if (RECORD_ID.matcher(question).find()) return List.of();
        String normalized = question.toLowerCase(Locale.ROOT).strip().replaceAll("[?.!]+$", "");
        if (normalized.matches(".*(?:other cases?|cross[- ]case|cases? (?:linked|related|connected)).*")) {
            return List.of("related-cases");
        }
        if (normalized.matches("(?:who|which (?:person|individual))\\b.*\\b(?:victim|criminal|offender|culprit|perpetrator|guilty)\\b.*")
                || normalized.matches("(?:is|was)\\b.*\\bguilty\\b.*")) {
            return List.of("reviewed-findings", "participants", "artifacts");
        }
        return switch (normalized) {
            case "what happened", "what happened in this case", "what might have happened", "analyze this case",
                 "summarize this case", "give me a case summary" ->
                    List.of("timing", "locations", "relationships", "reviewed-findings");
            case "what is the evidence time window and timeline", "when did the event happen", "when did it happen",
                 "when might it have happened", "when did the crime happen", "what is the timeline" -> List.of("timing");
            case "who appears in the case records", "who is involved", "who was involved", "who are involved",
                 "who are the people involved" -> List.of("participants", "reviewed-findings");
            case "what locations appear in the evidence", "where did it happen", "where did the event happen",
                 "where might it have happened", "where did the crime happen" -> List.of("locations", "timing");
            case "which artifacts are most relevant", "what evidence do we have", "what are the most important artifacts" ->
                    List.of("artifacts", "coverage");
            case "what relationships or causal links does the evidence support", "how are they related",
                 "how is the evidence related", "how are the records related" -> List.of("relationships", "related-cases");
            default -> List.of();
        };
    }

    private static AIAnalysisResponse answerFromOverview(CaseAnalysisResponse overview, List<String> sectionIds, boolean concise) {
        List<Statement> statements = new ArrayList<>();
        List<Statement> extraStatements = new ArrayList<>();
        List<String> answer = new ArrayList<>();
        for (String id : sectionIds) {
            var section = overview.sections().stream().filter(entry -> entry.id().equals(id)).findFirst().orElseThrow();
            if (section.items().isEmpty()) {
                answer.add(id.equals("related-cases")
                        ? "No exact identifier link to another accessible case appeared in the inspected records."
                        : section.title() + ": insufficient supporting observations in the selected case.");
                continue;
            }
            if (concise) {
                var item = id.equals("timing") ? section.items().stream()
                        .filter(entry -> entry.title().equals("Candidate window from device observations"))
                        .findFirst().orElse(section.items().getFirst()) : section.items().getFirst();
                String heading = switch (id) {
                    case "timing" -> "Time to review";
                    case "locations" -> "Location evidence";
                    case "relationships" -> "Communication and links";
                    case "reviewed-findings" -> "Reviewed finding";
                    default -> section.title();
                };
                String detail = item.shortDetail() != null ? item.shortDetail()
                        : item.title() + ". " + item.detail().replaceFirst("^Reviewed workspace finding\\. ", "");
                answer.add(heading + "\n" + truncate(detail.replaceAll("\\s+", " "), 350));
            } else {
                answer.add(section.title() + ": " + section.items().stream().limit(3)
                        .map(item -> item.title() + " — " + item.detail())
                        .collect(Collectors.joining(" ")));
            }
            var observations = section.items().stream().filter(item -> !item.evidenceIds().isEmpty()).limit(6)
                    .map(item -> new Statement(item.title() + ". " + item.detail(),
                            item.title().startsWith("Potential") || item.title().startsWith("Candidate")
                                    ? "INFERENCE" : "RECORD_FACT", item.evidenceIds())).toList();
            if (concise && !observations.isEmpty()) {
                statements.add(observations.getFirst());
                extraStatements.addAll(observations.subList(1, observations.size()));
            } else {
                statements.addAll(observations);
            }
        }
        statements.addAll(extraStatements);
        if (sectionIds.contains("reviewed-findings")) {
            answer.add(concise ? "A person's role needs independent confirmation."
                    : "The available records and reviewed findings require independent corroboration before assigning an investigative role.");
        }
        if (concise && overview.evidenceCount() == 0) {
            answer = List.of("This case has no imported evidence records to analyze.");
        }
        return new AIAnalysisResponse("ASK", "local-case-analysis", null,
                overview.evidenceCount() == 0 ? "NO_EVIDENCE" : "COMPLETED",
                String.join("\n\n", answer), false, List.copyOf(statements), List.of(), List.of(), overview.limitations(),
                DISCLAIMER, overview.evidenceCount(), overview.evidenceCount(), 0, overview.generatedAt());
    }

    public AIAnalysisResponse.Status status() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(serviceUrl + "/v1/config"))
                    .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET().build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return new AIAnalysisResponse.Status(false, "unavailable", null, null, false, false,
                        "AI service responded with HTTP " + response.statusCode() + ".", serviceUrl);
            }
            JsonNode node = objectMapper.readTree(response.body());
            return new AIAnalysisResponse.Status(true, text(node, "engine"), text(node, "provider"), text(node, "model"),
                    node.path("llmConfigured").asBoolean(false), node.path("externalProcessingAllowed").asBoolean(false),
                    text(node, "message"), serviceUrl);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new AIAnalysisResponse.Status(false, "unavailable", null, null, false, false,
                    "AI service is not reachable at the configured URL. The assistant will use the backend keyword fallback.", serviceUrl);
        }
    }

    // ------------------------------------------------------------------ retrieval

    /**
     * Chooses the records sent to the AI service. With a question, records are ranked by term matches
     * (and normalized phone matches); without one, the most recent records are used.
     */
    static List<Evidence> select(List<Evidence> all, String question, AIAnalysisResponse.Task task, int maxRecords) {
        if (task == AIAnalysisResponse.Task.ASK) {
            Matcher matcher = RECORD_ID.matcher(question);
            Set<Long> ids = new LinkedHashSet<>();
            while (matcher.find()) ids.add(Long.parseLong(matcher.group(1) == null ? matcher.group(2) : matcher.group(1)));
            if (!ids.isEmpty()) return all.stream().filter(row -> ids.contains(row.getId())).limit(maxRecords).toList();
        }
        List<String> terms = terms(question);
        List<String> phoneKeys = Arrays.stream(question.split("[\\s,;]+"))
                .map(CorrelationEngine::phoneKey).filter(Objects::nonNull).distinct().toList();
        boolean ranked = !terms.isEmpty() || !phoneKeys.isEmpty();

        if (!ranked) {
            if (task == AIAnalysisResponse.Task.SEARCH || task == AIAnalysisResponse.Task.ASK) {
                return List.of();
            }
            return all.stream()
                    .sorted(Comparator.comparing((Evidence e) -> e.getEventTime() == null ? Instant.MIN : e.getEventTime()).reversed()
                            .thenComparing(Evidence::getId))
                    .limit(maxRecords)
                    .sorted(Comparator.comparing(Evidence::getId))
                    .toList();
        }

        record Scored(Evidence evidence, int score) {}
        List<Scored> scored = new ArrayList<>();
        for (Evidence e : all) {
            int score = score(e, terms, phoneKeys);
            if (score > 0) {
                scored.add(new Scored(e, score));
            }
        }
        List<Evidence> matches = scored.stream()
                .sorted(Comparator.comparingInt((Scored s) -> -s.score()).thenComparing(s -> s.evidence().getId()))
                .limit(maxRecords)
                .map(Scored::evidence)
                .toList();
        if (matches.isEmpty() && (task == AIAnalysisResponse.Task.SUMMARIZE || task == AIAnalysisResponse.Task.ENTITIES)) {
            return select(all, "", task, maxRecords);
        }
        return matches;
    }

    static List<String> terms(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        return Arrays.stream(question.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}@.+_-]+"))
                .map(token -> token.replaceAll("^[.+_-]+|[.+_-]+$", ""))
                .filter(token -> token.length() >= 2 && !STOPWORDS.contains(token))
                .distinct()
                .toList();
    }

    private static int score(Evidence e, List<String> terms, List<String> phoneKeys) {
        int score = 0;
        String primary = join(e.getContent(), e.getTitle()).toLowerCase(Locale.ROOT);
        String secondary = join(e.getSource(), e.getTarget(), e.getPhoneNumber(), e.getContactName(),
                e.getLocation(), e.getArtifactType(), e.getApplicationSource(), e.getFileName(),
                e.getSourceFile() == null ? null : e.getSourceFile().getOriginalFileName(), e.getSourceRecordRef(),
                e.getDevice() == null ? null : e.getDevice().getDeviceName(), e.getOriginalTimestamp(),
                e.getEventTime() == null ? null : e.getEventTime().toString())
                .toLowerCase(Locale.ROOT);
        for (String term : terms) {
            if (primary.contains(term)) {
                score += 3;
            }
            if (secondary.contains(term)) {
                score += 2;
            }
        }
        for (String key : phoneKeys) {
            for (String value : new String[]{e.getSource(), e.getTarget(), e.getPhoneNumber()}) {
                if (key.equals(CorrelationEngine.phoneKey(value))) {
                    score += 5;
                }
            }
        }
        return score;
    }

    // ------------------------------------------------------------------ AI service call and grounding

    private record SemanticResults(List<Long> ids, String limitation) {}

    private SemanticResults semanticMatches(List<Evidence> all, List<Evidence> lexical, String question) {
        Map<Long, String> candidates = new LinkedHashMap<>();
        for (List<Evidence> records : List.of(lexical, all)) {
            for (Evidence record : records) {
                if (record.getContent() == null || record.getContent().isBlank() || candidates.containsKey(record.getId())) continue;
                if (candidates.size() > SEMANTIC_SCAN_LIMIT) break;
                candidates.put(record.getId(), truncate(record.getContent(), 1200));
            }
        }
        String limitation = candidates.size() > SEMANTIC_SCAN_LIMIT
                ? "Semantic search covered up to " + SEMANTIC_SCAN_LIMIT + " text records. Keyword search covered the full case."
                : null;
        var unavailable = new SemanticResults(List.of(), "Semantic search was unavailable. Keyword results are shown.");
        var rows = candidates.entrySet().stream().limit(SEMANTIC_SCAN_LIMIT)
                .map(entry -> Map.of("id", entry.getKey(), "text", entry.getValue())).toList();
        var scores = new HashMap<Long, Double>();
        long deadline = System.nanoTime() + Duration.ofSeconds(Math.min(25, timeout.toSeconds())).toNanos();
        try {
            for (int from = 0; from < rows.size(); from += SEMANTIC_BATCH_SIZE) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return unavailable;
                var batch = rows.subList(from, Math.min(from + SEMANTIC_BATCH_SIZE, rows.size()));
                var allowed = batch.stream().map(row -> row.get("id")).collect(Collectors.toSet());
                var request = HttpRequest.newBuilder(URI.create(serviceUrl + "/v1/assist/semantic"))
                        .timeout(Duration.ofNanos(remaining))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(
                                Map.of("question", question, "records", batch))))
                        .build();
                var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) return unavailable;
                for (JsonNode match : objectMapper.readTree(response.body())) {
                    long id = match.path("id").asLong();
                    double score = match.path("score").asDouble(Double.NaN);
                    if (allowed.contains(id) && Double.isFinite(score)) scores.merge(id, score, Math::max);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unavailable;
        } catch (java.io.IOException failed) {
            return unavailable;
        }
        var ids = scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(SEMANTIC_RESULT_LIMIT).map(Map.Entry::getKey).toList();
        return new SemanticResults(ids, limitation);
    }

    private AIAnalysisResponse callAiService(AIAnalysisResponse.Task task, String question, List<Evidence> selected, int available,
                                             boolean localOnly, List<Long> semanticIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("task", task.name().toLowerCase(Locale.ROOT));
        body.put("question", question);
        body.put("records", selected.stream().map(AIAnalysisService::toPayload).toList());
        if (!semanticIds.isEmpty()) body.put("semanticIds", semanticIds);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(serviceUrl + (localOnly ? "/v1/assist/local" : "/v1/assist")))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("AI service returned HTTP {}", response.statusCode());
                return fallback(task, question, selected, available, "AI service returned HTTP " + response.statusCode() + ".");
            }
            return ground(task, objectMapper.readTree(response.body()), selected, available);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("AI service unavailable: {}", ex.getClass().getSimpleName());
            return fallback(task, question, selected, available, "AI service unavailable (" + ex.getClass().getSimpleName() + ").");
        }
    }

    /**
     * Validates an AI service response against the records that were actually sent.
     */
    static AIAnalysisResponse ground(AIAnalysisResponse.Task task, JsonNode node, List<Evidence> sent, int available) {
        Map<Long, Evidence> allowed = sent.stream().collect(Collectors.toMap(Evidence::getId, e -> e, (a, b) -> a, LinkedHashMap::new));
        int dropped = 0;
        List<String> limitations = new ArrayList<>();
        node.path("limitations").forEach(item -> {
            if (item.isTextual()) {
                limitations.add(truncate(item.asText(), 500));
            }
        });

        List<Statement> statements = new ArrayList<>();
        for (JsonNode item : node.path("statements")) {
            List<Long> ids = validIds(item.path("evidenceIds"), allowed.keySet());
            String text = truncate(item.path("text").asText(""), 2000);
            if (ids.isEmpty() || text.isBlank()) {
                dropped++;
                continue;
            }
            String kind = item.path("kind").asText("INFERENCE").toUpperCase(Locale.ROOT);
            if (!Set.of("RECORD_FACT", "AGGREGATE", "INFERENCE").contains(kind)) {
                kind = "INFERENCE";
            }
            statements.add(new Statement(text, kind, ids));
        }

        List<Citation> citations = new ArrayList<>();
        Set<Long> cited = new HashSet<>();
        for (JsonNode item : node.path("citations")) {
            long id = item.path("evidenceId").asLong(-1);
            Evidence e = allowed.get(id);
            if (e == null) {
                dropped++;
                continue;
            }
            if (cited.add(id)) {
                // The snippet always comes from the stored record, never from the AI response.
                citations.add(citation(e, truncate(item.path("reason").asText(""), 500)));
            }
        }

        List<EntityMention> entities = new ArrayList<>();
        for (JsonNode item : node.path("entities")) {
            String value = truncate(item.path("value").asText(""), 255).trim();
            List<Long> ids = validIds(item.path("evidenceIds"), allowed.keySet()).stream()
                    .filter(id -> appearsIn(value, allowed.get(id)))
                    .toList();
            if (value.isEmpty() || ids.isEmpty()) {
                dropped++;
                continue;
            }
            entities.add(new EntityMention(truncate(item.path("type").asText("OTHER").toUpperCase(Locale.ROOT), 40), value, ids));
        }

        String engine = text(node, "engine") == null ? "unknown" : text(node, "engine");
        String answer = truncate(node.path("answer").asText(""), 8000);
        Matcher matcher = BRACKET_CITATION.matcher(answer);
        Set<Long> unknownRefs = new TreeSet<>();
        while (matcher.find()) {
            long id = Long.parseLong(matcher.group(1));
            if (!allowed.containsKey(id)) {
                unknownRefs.add(id);
            }
        }
        if (!unknownRefs.isEmpty()) {
            limitations.add("The answer text referenced record IDs that were not supplied " + unknownRefs + "; treat those parts as unsupported.");
            dropped += unknownRefs.size();
        }
        if (dropped > 0) {
            limitations.add(dropped + " item(s) were removed because they cited records that were not supplied or values not found in the cited records.");
        }
        if (sent.size() < available) {
            limitations.add("Only " + sent.size() + " of " + available + " case record(s) were provided to the assistant.");
        }
        boolean aiText = "llm".equalsIgnoreCase(engine);
        return new AIAnalysisResponse(task.name(), engine, text(node, "model"), "COMPLETED", answer, aiText, statements, citations,
                entities, limitations, DISCLAIMER, sent.size(), available, dropped, Instant.now());
    }

    static AIAnalysisResponse fallback(AIAnalysisResponse.Task task, String question, List<Evidence> selected, int available, String reason) {
        List<Citation> citations = selected.stream().limit(25).map(e -> citation(e,
                question.isBlank() ? "Recent record in scope." : "Contains terms from the query.")).toList();
        List<Statement> statements = selected.stream().limit(25).map(e -> new Statement(
                describe(e), "RECORD_FACT", List.of(e.getId()))).toList();

        Map<String, EntityMention> entities = new LinkedHashMap<>();
        for (Evidence e : selected) {
            for (CorrelationEngine.Identifier id : CorrelationEngine.allIdentifiers(e)) {
                entities.compute(id.key(), (key, existing) -> {
                    List<Long> ids = new ArrayList<>(existing == null ? List.of() : existing.evidenceIds());
                    if (!ids.contains(e.getId())) {
                        ids.add(e.getId());
                    }
                    return new EntityMention(id.type(), existing == null ? id.raw() : existing.value(), ids);
                });
            }
        }
        List<String> limitations = new ArrayList<>();
        limitations.add(reason + " Results are keyword matches and identifiers extracted by the backend; no AI interpretation was performed.");
        if (selected.size() < available) {
            limitations.add("Only " + selected.size() + " of " + available + " case record(s) were considered.");
        }
        String answer = "AI analysis is unavailable. " + selected.size() + " record(s) "
                + (question.isBlank() ? "in scope are" : "matched the query and are") + " listed below for manual review.";
        return new AIAnalysisResponse(task.name(), "backend-keyword-fallback", null, "FALLBACK", answer, false, statements, citations,
                new ArrayList<>(entities.values()), limitations, DISCLAIMER, selected.size(), available, 0, Instant.now());
    }

    private static Map<String, Object> toPayload(Evidence e) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", e.getId());
        record.put("originalTimestamp", e.getOriginalTimestamp());
        record.put("originalTimezone", e.getOriginalTimezone());
        record.put("latitude", e.getLatitude());
        record.put("longitude", e.getLongitude());
        record.put("locationSource", e.getLocationSource());
        record.put("locationAccuracyMeters", e.getLocationAccuracyMeters());
        record.put("locationEventTime", e.getLocationEventTime() == null ? null : e.getLocationEventTime().toString());
        record.put("locationTimestampStatus", e.getLocationTimestampStatus() == null ? null : e.getLocationTimestampStatus().name());
        record.put("locationOriginalTimestamp", e.getLocationOriginalTimestamp());
        record.put("locationOriginalTimezone", e.getLocationOriginalTimezone());
        record.put("applicationSource", e.getApplicationSource());
        record.put("communicationDirection", e.getCommunicationDirection());
        record.put("callDurationSeconds", e.getCallDurationSeconds());
        record.put("communicationGroup", e.getCommunicationGroup());
        record.put("fileName", e.getFileName());
        record.put("sourceFileName", e.getSourceFile() == null ? null : e.getSourceFile().getOriginalFileName());
        record.put("sourceRecordRef", e.getSourceRecordRef());
        record.put("type", EvidenceCategories.normalizeType(e.getArtifactType()));
        record.put("category", EvidenceCategories.resolve(e.getArtifactType()).name());
        record.put("time", e.getEventTime() == null ? null : e.getEventTime().toString());
        record.put("timestampStatus", e.getTimestampStatus() == null ? null : e.getTimestampStatus().name());
        record.put("title", e.getTitle());
        record.put("content", truncate(e.getContent(), 2000));
        record.put("source", e.getSource());
        record.put("target", e.getTarget());
        record.put("phoneNumber", e.getPhoneNumber());
        record.put("contactName", e.getContactName());
        record.put("location", e.getLocation());
        record.put("device", e.getDevice() == null ? null : e.getDevice().getDeviceName());
        return record;
    }

    private static Citation citation(Evidence e, String reason) {
        String snippet = e.getContent() != null ? e.getContent() : e.getTitle();
        return new Citation(e.getId(), reason, truncate(snippet, 240), e.getArtifactType(), e.getEventTime(),
                e.getDevice() == null ? null : e.getDevice().getDeviceName());
    }

    private static String describe(Evidence e) {
        StringBuilder text = new StringBuilder(EvidenceCategories.normalizeType(e.getArtifactType()));
        text.append(e.getEventTime() == null ? " (no timestamp)" : " at " + e.getEventTime());
        if (e.getSource() != null || e.getTarget() != null) {
            text.append(" from ").append(e.getSource() == null ? "?" : e.getSource()).append(" to ").append(e.getTarget() == null ? "?" : e.getTarget());
        }
        String body = e.getContent() != null ? e.getContent() : e.getTitle();
        if (body != null) {
            text.append(": \"").append(truncate(body, 160)).append('"');
        }
        return text.toString();
    }

    private static boolean appearsIn(String value, Evidence e) {
        if (e == null || value.isBlank()) {
            return false;
        }
        String haystack = join(e.getTitle(), e.getContent(), e.getSource(), e.getTarget(), e.getPhoneNumber(), e.getContactName(),
                e.getLocation()).toLowerCase(Locale.ROOT);
        if (haystack.contains(value.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String key = CorrelationEngine.phoneKey(value);
        if (key != null) {
            for (String field : new String[]{e.getSource(), e.getTarget(), e.getPhoneNumber()}) {
                if (key.equals(CorrelationEngine.phoneKey(field))) {
                    return true;
                }
            }
            return haystack.replaceAll("\\D", "").contains(key);
        }
        return false;
    }

    private static List<Long> validIds(JsonNode array, Set<Long> allowed) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode id : array) {
            long value = id.asLong(-1);
            if (allowed.contains(value) && !ids.contains(value)) {
                ids.add(value);
            }
        }
        return ids;
    }

    private static String join(String... values) {
        return Arrays.stream(values).filter(Objects::nonNull).collect(Collectors.joining(" "));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max - 1) + "…" : value;
    }
}
