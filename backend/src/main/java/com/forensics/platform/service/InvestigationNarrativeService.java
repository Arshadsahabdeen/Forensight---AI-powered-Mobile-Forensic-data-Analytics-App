package com.forensics.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forensics.platform.dto.RelationshipGraphDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/** Only a fixed vocabulary and aggregate counts are sent to the narrative service. */
@Service
public class InvestigationNarrativeService {
    private static final Narrative LOCAL = new Narrative("LOCAL", List.of());
    private static final Map<String, String> SECTION_FACTS = Map.of(
            "timing", "TIMING_OBSERVATIONS", "locations", "LOCATION_OBSERVATIONS",
            "participants", "PARTICIPANT_OBSERVATIONS", "relationships", "RELATIONSHIP_OBSERVATIONS",
            "artifacts", "PRIORITY_ARTIFACTS", "related-cases", "RELATED_CASES", "reviewed-findings", "REVIEWED_FINDINGS"
    );

    private final CaseAccessService access;
    private final CaseAnalysisService analysis;
    private final RelationshipGraphService relationships;
    private final ObjectMapper json;
    private final boolean enabled;
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public InvestigationNarrativeService(CaseAccessService access, CaseAnalysisService analysis,
                                         RelationshipGraphService relationships, ObjectMapper json,
                                         @Value("${app.ai.gemini-narratives:false}") boolean enabled,
                                         @Value("${app.ai.service-url:http://localhost:8000}") String serviceUrl) {
        this.access = access;
        this.analysis = analysis;
        this.relationships = relationships;
        this.json = json;
        this.enabled = enabled;
        this.endpoint = URI.create(serviceUrl.replaceFirst("/+$", "") + "/v1/narrative");
    }

    public record Narrative(String status, List<Point> points) {}
    public record Point(String text, List<Long> evidenceIds) {}
    private record Fact(String code, int count, Integer secondCount) {}
    private record EvidenceFact(Fact fact, List<Long> evidenceIds) {}

    public Narrative caseSummary(Long caseId, Authentication actor) {
        if (!enabled) {
            access.requireViewable(caseId, actor);
            return LOCAL;
        }
        var briefing = analysis.analyze(caseId, actor);
        if (briefing.evidenceCount() == 0) return LOCAL;
        List<EvidenceFact> facts = new ArrayList<>();
        facts.add(count("EVIDENCE_RECORDS", briefing.evidenceCount()));
        facts.add(count("DEVICES", briefing.deviceCount()));
        facts.add(count("SOURCE_FILES", briefing.fileCount()));
        facts.add(count("EVIDENCE_LIMITATIONS", briefing.limitations().size()));
        for (var section : briefing.sections()) {
            String code = SECTION_FACTS.get(section.id());
            if (code == null || section.items().isEmpty()) continue;
            List<Long> citations = section.items().stream().flatMap(item -> item.evidenceIds().stream()).distinct().limit(4).toList();
            facts.add(new EvidenceFact(new Fact(code, section.items().size(), null), citations));
        }
        return describe("CASE", facts);
    }

    public Narrative comparison(Long caseId, Long otherCaseId, Authentication actor) {
        if (Objects.equals(caseId, otherCaseId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose two different cases");
        }
        if (!enabled) {
            access.requireViewable(caseId, actor);
            access.requireViewable(otherCaseId, actor);
            return LOCAL;
        }
        var graph = relationships.buildCaseGraph(caseId, List.of(otherCaseId), null, false, 0, 10, actor);
        List<EvidenceFact> facts = graph.comparisons().getFirst().signals().stream().limit(8)
                .map(InvestigationNarrativeService::comparisonFact).toList();
        return facts.isEmpty() ? LOCAL : describe("COMPARISON", facts);
    }

    private static EvidenceFact count(String code, int count) {
        return new EvidenceFact(new Fact(code, count, null), List.of());
    }

    private static EvidenceFact comparisonFact(RelationshipGraphDto.ComparisonSignal signal) {
        String code = switch (signal.type()) {
            case "POSSIBLE_IDENTITY" -> "POSSIBLE_IDENTITY";
            case "CORROBORATED_COMMUNICATION" -> "CORROBORATED_COMMUNICATION";
            default -> {
                if (signal.label().startsWith("Wi-Fi BSSID ")) yield "SHARED_WIFI";
                if (signal.label().matches("\\+?[0-9]{7,15}")) yield "SHARED_PHONE";
                if (signal.label().matches("[^ @]+@[^ @]+\\.[^ @]+")) yield "SHARED_EMAIL";
                yield "SHARED_IDENTIFIER";
            }
        };
        return new EvidenceFact(new Fact(code, signal.firstEvidence().count(), signal.secondEvidence().count()),
                Stream.concat(signal.firstEvidence().evidenceIds().stream().limit(2),
                        signal.secondEvidence().evidenceIds().stream().limit(2)).distinct().toList());
    }

    private Narrative describe(String kind, List<EvidenceFact> facts) {
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(28))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(
                            Map.of("kind", kind, "facts", facts.stream().map(EvidenceFact::fact).toList())))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return LOCAL;
            var answer = json.readTree(response.body());
            String status = answer.path("status").asText();
            if ("LIMITED".equals(status)) return new Narrative("LIMITED", List.of());
            if (!"GEMINI".equals(status)) return LOCAL;
            List<Point> points = new ArrayList<>();
            for (var point : answer.path("points")) {
                LinkedHashSet<Long> citations = new LinkedHashSet<>();
                var refs = point.path("refs");
                if (!refs.isArray() || refs.isEmpty()) return LOCAL;
                for (var ref : refs) {
                    int index = ref.asInt(0) - 1;
                    if (!ref.isIntegralNumber() || index < 0 || index >= facts.size()) return LOCAL;
                    citations.addAll(facts.get(index).evidenceIds());
                }
                String text = point.path("text").asText().strip();
                if (text.isEmpty() || text.length() > 360 || points.size() >= 5) return LOCAL;
                points.add(new Point(text, List.copyOf(citations)));
            }
            return points.isEmpty() ? LOCAL : new Narrative("GEMINI", List.copyOf(points));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return LOCAL;
        } catch (IOException ex) {
            return LOCAL;
        }
    }
}
