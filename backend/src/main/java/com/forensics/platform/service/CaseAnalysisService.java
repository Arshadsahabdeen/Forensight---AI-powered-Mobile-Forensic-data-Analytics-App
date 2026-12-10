package com.forensics.platform.service;

import com.forensics.platform.dto.CaseAnalysisResponse;
import com.forensics.platform.dto.CaseAnalysisResponse.Item;
import com.forensics.platform.dto.CaseAnalysisResponse.Section;
import com.forensics.platform.dto.GeoDtos.Filters;
import com.forensics.platform.dto.GeoDtos.Point;
import com.forensics.platform.entity.Evidence;
import com.forensics.platform.entity.InvestigationFinding;
import com.forensics.platform.entity.NormalizedEvidenceCategory;
import com.forensics.platform.entity.TimestampStatus;
import com.forensics.platform.repository.DeviceRepository;
import com.forensics.platform.repository.EvidenceRepository;
import com.forensics.platform.repository.EvidenceRepository.AssistantIdentifierRow;
import com.forensics.platform.repository.EvidenceSourceFileRepository;
import com.forensics.platform.repository.GeoRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class CaseAnalysisService {

    private static final int MAX_COMPARISON_ROWS = 30_000;
    private static final int MAX_GEO_POINTS = 2_000;
    private static final int WINDOW_MINUTES = 15;
    private static final DateTimeFormatter DISPLAY_TIME =
            DateTimeFormatter.ofPattern("d MMM yyyy 'at' HH:mm:ss 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[a-z0-9]{2,}", Pattern.CASE_INSENSITIVE);
    private static final Comparator<Evidence> CHRONOLOGICAL = Comparator.comparing(Evidence::getEventTime)
            .thenComparing(Evidence::getId);
    private static final Filters ALL_LOCATIONS = new Filters(null, null, null, null, null);

    private final CaseAccessService access;
    private final EvidenceRepository evidence;
    private final DeviceRepository devices;
    private final EvidenceSourceFileRepository files;
    private final GeoRepository locations;
    private final WorkspaceService workspace;
    private final CommunicationService communications;

    public CaseAnalysisService(CaseAccessService access, EvidenceRepository evidence, DeviceRepository devices,
                               EvidenceSourceFileRepository files, GeoRepository locations, WorkspaceService workspace,
                               CommunicationService communications) {
        this.access = access;
        this.evidence = evidence;
        this.devices = devices;
        this.files = files;
        this.locations = locations;
        this.workspace = workspace;
        this.communications = communications;
    }

    @Transactional(readOnly = true)
    public CaseAnalysisResponse analyze(long caseId, Authentication authentication) {
        var investigation = access.requireViewable(caseId, authentication);
        var records = evidence.findAllForCase(caseId);
        var deviceList = devices.findByInvestigationCaseId(caseId);
        var originals = files.findByInvestigationCaseIdOrderByImportedAtDesc(caseId);
        var byType = records.stream().collect(Collectors.groupingBy(row -> EvidenceCategories.normalizeType(row.getArtifactType()),
                TreeMap::new, Collectors.counting()));
        var dated = records.stream().filter(row -> row.getEventTime() != null).sorted(CHRONOLOGICAL).toList();
        var exact = dated.stream().filter(row -> row.getTimestampStatus() == TimestampStatus.EXACT).toList();
        var points = locations.points(caseId, ALL_LOCATIONS, 0, MAX_GEO_POINTS + 1);
        var matches = GeoAnalysis.coOccurrences(points.stream().limit(MAX_GEO_POINTS).toList(), 100, WINDOW_MINUTES, 0, 5);
        var gaps = new ArrayList<String>();
        gaps.add("Record times and coordinates describe device observations. An event time, physical presence and causal sequence require corroboration.");
        gaps.add("A name, contact label, identifier or device association is a lead. Assigning victim or offender roles requires independently supported findings.");
        if (records.isEmpty()) gaps.add("Import evidence to build a timeline and review leads.");
        if (dated.size() < records.size()) gaps.add((records.size() - dated.size()) + " records have no usable normalized event time.");
        if (exact.size() < dated.size()) gaps.add((dated.size() - exact.size()) + " dated records have an assumed, date-only or legacy timestamp.");
        if (points.size() > MAX_GEO_POINTS || matches.truncated()) {
            gaps.add("The spatial comparison reached its processing limit. Use Geospatial Investigation with a narrower date or device filter.");
        }
        Map<String, LinkedHashSet<Long>> identifiers = new LinkedHashMap<>();
        records.stream().sorted(Comparator.comparing(Evidence::getId)).forEach(row ->
                exactIdentifiers(row.getSource(), row.getTarget(), row.getPhoneNumber()).forEach(key ->
                        identifiers.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(row.getId())));
        var comparison = compareCases(caseId, identifiers, authentication);
        if (comparison.truncated()) gaps.add("The cross-case scan reached " + MAX_COMPARISON_ROWS
                + " identifier-bearing comparison records. Older records may contain additional links.");
        List<Section> sections = List.of(
                new Section("timing", "When it may have happened", "Recorded coverage and candidate windows for review.", timing(dated, exact, matches)),
                new Section("locations", "Where it may have happened", "Device-recorded locations, accuracy and potential proximity.",
                        locationItems(records, points, matches)),
                new Section("participants", "People and identifiers", "Names and identifiers as they appear in stored records.",
                        participants(records)),
                new Section("relationships", "How the records relate", "Observed communications and proximity leads.",
                        relationships(records, matches)),
                new Section("artifacts", "Priority artifacts", "Review these records first for provenance, timing and corroboration.",
                        priority(caseId, records, matches)),
                new Section("related-cases", "Potential links to other cases",
                        "Compares full recorded phone numbers and email addresses in cases you can access.", comparison.items()),
                new Section("reviewed-findings", "Previously reviewed findings", "Investigator-reviewed workspace findings.",
                        reviewed(caseId, records)),
                new Section("coverage", "Evidence coverage", "Artifact counts, source file integrity and known gaps.",
                        coverage(records, byType, originals)));
        String summary = records.isEmpty() ? "This case has no imported evidence records to analyze."
                : String.format(Locale.ROOT,
                    "Reviewed %,d evidence records across %d registered devices and %d original files. "
                    + "%,d records have exact timestamps. %s %s",
                    records.size(), deviceList.size(), originals.size(), exact.size(),
                    matches.total() == 0 ? "No qualifying cross-device location pair was found in the inspected observations."
                        : matches.total() + " potential cross-device location pair(s) met the distance and time thresholds.",
                    comparison.items().isEmpty()
                        ? "The inspected records yielded no exact identifier link to another accessible case."
                        : "Exact identifiers also appear in " + comparison.caseCount() + " other accessible case(s).");
        return new CaseAnalysisResponse(caseId, investigation.getCaseNumber(), investigation.getTitle(), Instant.now(),
                records.size(), deviceList.size(), originals.size(), summary, sections, List.copyOf(gaps));
    }

    private static List<Item> timing(List<Evidence> dated, List<Evidence> exact, GeoAnalysis.CorrelationPage matches) {
        List<Item> items = new ArrayList<>();
        if (!dated.isEmpty()) {
            Evidence first = dated.getFirst();
            Evidence last = dated.getLast();
            items.add(new Item("Recorded time span", first.getEventTime() + " to " + last.getEventTime()
                    + ". Endpoint timestamp derivation: " + status(first.getTimestampStatus()) + " / " + status(last.getTimestampStatus()) + ".",
                    Stream.of(first.getId(), last.getId()).distinct().toList(), null,
                    "Records span " + DISPLAY_TIME.format(first.getEventTime()) + " to "
                            + DISPLAY_TIME.format(last.getEventTime()) + ". The event time is unconfirmed."));
        }
        if (!matches.items().isEmpty()) {
            var pair = matches.items().getFirst();
            items.add(new Item("Candidate window from device observations",
                    pair.first().timestamp() + " to " + pair.second().timestamp()
                    + ". This is the span of a nearby pair, subject to the recorded timestamp derivations.",
                    List.of(pair.first().evidenceId(), pair.second().evidenceId()), null,
                    "Check the device observations from " + DISPLAY_TIME.format(pair.first().timestamp()) + " to "
                            + DISPLAY_TIME.format(pair.second().timestamp()) + ". The event time is unconfirmed."));
        }
        if (exact.size() > 1) {
            int bestStart = 0, bestEnd = 0, start = 0;
            var interval = Duration.ofMinutes(WINDOW_MINUTES);
            for (int end = 0; end < exact.size(); end++) {
                while (Duration.between(exact.get(start).getEventTime(), exact.get(end).getEventTime()).compareTo(interval) > 0) start++;
                if (end - start > bestEnd - bestStart) {
                    bestStart = start;
                    bestEnd = end;
                }
            }
            if (bestEnd > bestStart) {
                var first = exact.get(bestStart);
                var last = exact.get(bestEnd);
                items.add(new Item("Densest recorded activity window",
                        (bestEnd - bestStart + 1) + " exact-timestamp records from " + first.getEventTime()
                        + " to " + last.getEventTime() + ". Activity volume can reflect what the extraction captured.",
                        Stream.concat(Stream.of(first.getId(), last.getId()),
                                exact.subList(bestStart, Math.min(bestEnd + 1, bestStart + 6)).stream().map(Evidence::getId))
                                .distinct().toList()));
            }
        }
        return items;
    }

    private static List<Item> locationItems(List<Evidence> records, List<Point> points, GeoAnalysis.CorrelationPage matches) {
        List<Item> result = new ArrayList<>();
        for (var pair : matches.items()) {
            result.add(new Item("Potential co-occurrence", String.format(Locale.ROOT,
                    "%s and %s recorded observations %.1f m and %d seconds apart. Timestamp derivation: %s / %s.",
                    pair.first().deviceName(), pair.second().deviceName(), pair.distanceMeters(),
                    pair.timeDifferenceSeconds(), pair.first().timestampStatus(), pair.second().timestampStatus()),
                    List.of(pair.first().evidenceId(), pair.second().evidenceId()), null,
                    String.format(Locale.ROOT, "Devices %s and %s logged locations about %.0f m and %d seconds apart. "
                                    + "Who was there remains unconfirmed.",
                            pair.first().deviceName(), pair.second().deviceName(), pair.distanceMeters(),
                            pair.timeDifferenceSeconds())));
        }
        points.stream().limit(8).map(point -> new Item(
                point.location() == null || point.location().isBlank() ? point.deviceName() : point.location(),
                String.format(Locale.ROOT, "%.5f, %.5f · %s · %s · %s%s", point.latitude(), point.longitude(),
                    point.timestamp() == null ? "Undated" : point.timestamp(), point.timestampStatus(),
                    point.source() == null ? "Source unspecified" : point.source(),
                    point.accuracyMeters() == null ? "" : " · reported accuracy " + point.accuracyMeters() + " m"),
                List.of(point.evidenceId()), null,
                point.location() != null && !point.location().isBlank()
                        ? "A device record lists " + point.location().strip() + "."
                        : String.format(Locale.ROOT, "A device logged coordinates %.5f, %.5f.", point.latitude(), point.longitude())))
                .forEach(result::add);
        Map<String, Set<Long>> placeLabels = index(records, row ->
                Stream.ofNullable(row.getLocation()).filter(value -> !value.isBlank()).map(String::strip));
        result.addAll(top(placeLabels, 6, " records include this recorded place label. Check the cited context."));
        return result;
    }

    private static List<Item> participants(List<Evidence> records) {
        Map<String, Set<Long>> observed = index(records, row -> Stream.concat(
                Stream.of(row.getContactName()).filter(Objects::nonNull).filter(name -> !name.isBlank())
                        .map(name -> "Recorded name or label · " + name.strip()),
                CorrelationEngine.allIdentifiers(row).stream()
                        .filter(id -> id.type().equals("ACCOUNT") || id.type().equals("PHONE"))
                        .map(id -> "Recorded identifier · " + id.raw())));
        return top(observed, 16, " records reference this label or identifier.");
    }

    private static List<Item> relationships(List<Evidence> records, GeoAnalysis.CorrelationPage matches) {
        Map<String, Set<Long>> observed = index(records.stream()
                .filter(row -> EvidenceCategories.resolve(row.getArtifactType()) == NormalizedEvidenceCategory.COMMUNICATION)
                .toList(), row -> {
                    if (row.getSource() == null || row.getSource().isBlank() || row.getTarget() == null || row.getTarget().isBlank()) {
                        return Stream.empty();
                    }
                    return Stream.of(row.getSource().strip() + " → " + row.getTarget().strip());
                });
        List<Item> items = new ArrayList<>(top(observed, 8, " records show this source and target pairing."));
        if (matches.total() > 0) {
            var pair = matches.items().getFirst();
            items.add(new Item("Timing and location overlap", matches.total() + " potential nearby pair(s) qualify under 100 m / 15 min. "
                    + "Use the location section to inspect actual times and coordinates.",
                    List.of(pair.first().evidenceId(), pair.second().evidenceId())));
        }
        return items;
    }

    private static Map<String, Set<Long>> index(List<Evidence> records, Function<Evidence, Stream<String>> values) {
        Map<String, Set<Long>> result = new TreeMap<>();
        records.forEach(row -> values.apply(row).forEach(value ->
                result.computeIfAbsent(value, ignored -> new TreeSet<>()).add(row.getId())));
        return result;
    }

    private static List<Item> top(Map<String, Set<Long>> index, int limit, String suffix) {
        return index.entrySet().stream().sorted(Comparator.<Map.Entry<String, Set<Long>>>comparingInt(entry -> entry.getValue().size())
                .reversed().thenComparing(Map.Entry::getKey)).limit(limit)
                .map(entry -> new Item(entry.getKey(), entry.getValue().size() + suffix, entry.getValue().stream().limit(8).toList()))
                .toList();
    }


    private List<Item> priority(long caseId, List<Evidence> records, GeoAnalysis.CorrelationPage matches) {
        Map<Long, Evidence> byId = records.stream().collect(Collectors.toMap(Evidence::getId, Function.identity()));
        Map<Long, String> reasons = new LinkedHashMap<>();
        for (var pair : matches.items()) {
            reasons.putIfAbsent(pair.first().evidenceId(), "Supports a nearby cross-device observation.");
            reasons.putIfAbsent(pair.second().evidenceId(), "Supports a nearby cross-device observation.");
        }
        var reviewedAnomalies = communications.anomalies(caseId, com.forensics.platform.dto.CommunicationDtos.Filter.all(), 0, 5, true);
        List<Item> items = new ArrayList<>();
        for (var anomaly : reviewedAnomalies.content()) {
            if (!"RELEVANT".equals(anomaly.status().name())) continue;
            List<Long> ids = anomaly.evidenceIds().stream().filter(byId::containsKey).limit(8).toList();
            if (!ids.isEmpty()) {
                items.add(new Item(anomaly.type(), "Investigator marked this communication finding Relevant. "
                        + anomaly.explanation(), ids));
                ids.forEach(id -> reasons.putIfAbsent(id, "Cited by a reviewed communication finding."));
            }
        }
        var ranked = records.stream().sorted(Comparator.comparingInt(CaseAnalysisService::artifactPriority).reversed()
                .thenComparing(Evidence::getId)).toList();
        // Show at least one well-supported example from each available artifact type before repeats.
        var representedTypes = new HashSet<String>();
        for (Evidence row : ranked) {
            if (reasons.size() >= 20) break;
            var type = EvidenceCategories.normalizeType(row.getArtifactType());
            if (representedTypes.add(type)) reasons.putIfAbsent(row.getId(), "Representative " + type + " record.");
        }
        for (var entry : reasons.entrySet()) {
            if (items.size() >= 14) break;
            Evidence row = byId.get(entry.getKey());
            if (row == null) continue;
            String label = EvidenceCategories.normalizeType(row.getArtifactType());
            if (row.getTitle() != null && !row.getTitle().isBlank()) label += " · " + shorten(row.getTitle(), 95);
            String provenance = row.getSourceFile() == null ? "Original file reference unavailable."
                    : "Original file #" + row.getSourceFile().getId() + " · recorded integrity "
                      + row.getSourceFile().getIntegrityStatus() + ".";
            String snippet = row.getContent() == null || row.getContent().isBlank()
                    ? "" : " Source excerpt: “" + shorten(row.getContent(), 185) + "”.";
            items.add(new Item(label, entry.getValue() + " " + provenance + snippet, List.of(row.getId())));
        }
        return items;
    }

    private static int artifactPriority(Evidence row) {
        int score = row.getTimestampStatus() == TimestampStatus.EXACT ? 4 : 0;
        if (row.getSourceFile() != null && row.getSourceRecordRef() != null) score += 5;
        if (row.getLatitude() != null && row.getLongitude() != null) score += 3;
        if (row.getContent() != null && !row.getContent().isBlank()) score += 2;
        return score;
    }

    private List<Item> reviewed(long caseId, List<Evidence> records) {
        Set<Long> inCase = records.stream().map(Evidence::getId).collect(Collectors.toSet());
        return workspace.findingsFor(caseId).stream()
                .filter(finding -> finding.reviewStatus() == InvestigationFinding.ReviewStatus.REVIEWED)
                .limit(12)
                .map(finding -> new Item(finding.title(),
                        "Reviewed workspace finding. " + shorten(finding.description(), 450),
                        finding.evidence().stream().map(ref -> ref.id()).filter(inCase::contains).limit(12).toList()))
                .toList();
    }

    private static List<Item> coverage(List<Evidence> records, Map<String, Long> counts,
                                       List<com.forensics.platform.entity.EvidenceSourceFile> originals) {
        var items = new ArrayList<Item>();
        counts.forEach((type, count) -> items.add(new Item(type, count + " stored artifact(s).", List.of())));
        originals.stream().limit(12).forEach(file -> items.add(new Item("Original file #" + file.getId(),
                file.getOriginalFileName() + " · " + file.getProcessingStatus() + " · recorded integrity " + file.getIntegrityStatus(),
                List.of())));
        long noOriginal = records.stream().filter(row -> row.getSourceFile() == null).count();
        if (noOriginal > 0) items.add(new Item("Original file gaps", noOriginal + " record(s) lack an original file reference.", List.of()));
        if (originals.size() > 12) items.add(new Item("Additional original files",
                "See Files & integrity for the remaining " + (originals.size() - 12) + " files.", List.of()));
        return items;
    }

    private record Comparison(List<Item> items, boolean truncated, int caseCount) {}
    private record Match(AssistantIdentifierRow caseInfo, Map<String, Long> identifiers) {}

    private Comparison compareCases(long caseId, Map<String, LinkedHashSet<Long>> identifiers, Authentication authentication) {
        if (identifiers.isEmpty()) return new Comparison(List.of(), false, 0);
        var scope = access.accessibleCaseIds(authentication);
        var visible = scope.orElse(Set.of(0L));
        if (scope.isPresent() && visible.stream().noneMatch(id -> id != caseId)) return new Comparison(List.of(), false, 0);

        var rows = evidence.findAssistantComparisonRows(caseId, scope.isEmpty(), visible,
                PageRequest.of(0, MAX_COMPARISON_ROWS + 1));
        Map<Long, Match> links = new HashMap<>();
        for (var row : rows.subList(0, Math.min(MAX_COMPARISON_ROWS, rows.size()))) {
            for (String key : exactIdentifiers(row.getSource(), row.getTarget(), row.getPhoneNumber())) {
                if (!identifiers.containsKey(key)) continue;
                links.computeIfAbsent(row.getCaseId(), ignored -> new Match(row, new TreeMap<>()))
                        .identifiers().putIfAbsent(key, row.getEvidenceId());
            }
        }
        List<Item> items = links.values().stream()
                .sorted(Comparator.<Match>comparingInt(match -> match.identifiers().size()).reversed()
                        .thenComparing(match -> match.caseInfo().getCaseId()))
                .limit(12)
                .map(match -> {
                    var keys = match.identifiers().keySet().stream().limit(5).toList();
                    var ids = keys.stream().flatMap(key -> Stream.of(identifiers.get(key).getFirst(),
                            match.identifiers().get(key))).distinct().toList();
                    return new Item(match.caseInfo().getCaseNumber() + " · " + match.caseInfo().getCaseTitle(),
                            "Shared exact identifiers (" + match.identifiers().size() + "): " + String.join(", ", keys)
                                + ". These records establish a shared identifier and support further review.",
                            ids, match.caseInfo().getCaseId());
                }).toList();
        return new Comparison(items, rows.size() > MAX_COMPARISON_ROWS, links.size());
    }

    static Set<String> exactIdentifiers(String... values) {
        Set<String> keys = new LinkedHashSet<>();
        for (String raw : values) {
            if (raw == null) continue;
            String value = raw.strip();
            if (EMAIL.matcher(value).matches()) {
                keys.add(value.toLowerCase(Locale.ROOT));
            } else if (CorrelationEngine.phoneKey(value) != null) {
                // Preserve the entire number. A suffix match cannot support a cross-case lead.
                keys.add(value.replaceAll("\\D", ""));
            }
        }
        return keys;
    }

    private static String shorten(String value, int max) {
        if (value == null) return "";
        var flat = value.strip().replaceAll("\\s+", " ");
        return flat.length() <= max ? flat : flat.substring(0, max - 1) + "…";
    }

    private static String status(TimestampStatus status) {
        return status == null ? "unknown" : status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
