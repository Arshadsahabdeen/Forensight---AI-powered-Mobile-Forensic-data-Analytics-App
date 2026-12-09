package com.forensics.platform.service;

import com.forensics.platform.dto.RelationshipGraphDto.CaseScope;
import com.forensics.platform.dto.RelationshipGraphDto.CitationGroup;
import com.forensics.platform.dto.RelationshipGraphDto.Comparison;
import com.forensics.platform.dto.RelationshipGraphDto.ComparisonSignal;
import com.forensics.platform.entity.Evidence;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Summarizes the same rules used by the graph before the display graph is trimmed. */
final class CaseComparisonSummary {
    private static final int MAX_SIGNALS = 30;
    private static final int MAX_CITATIONS_PER_CASE = 12;

    private CaseComparisonSummary() {}

    static List<Comparison> build(List<CaseScope> scopes, List<Evidence> evidence,
                                  Map<String, Map<Long, Set<Long>>> exact,
                                  Map<String, Map<Long, Set<Long>>> identity,
                                  List<Set<Long>> corroborated) {
        Map<Long, Long> caseByRecord = new HashMap<>();
        Map<Long, Long> recordsByCase = new HashMap<>();
        for (Evidence row : evidence) {
            if (row.getDevice() == null || row.getDevice().getInvestigationCase() == null) continue;
            Long caseId = row.getDevice().getInvestigationCase().getId();
            caseByRecord.put(row.getId(), caseId);
            recordsByCase.merge(caseId, 1L, Long::sum);
        }

        List<Comparison> results = new ArrayList<>();
        for (int i = 0; i < scopes.size(); i++) {
            for (int j = i + 1; j < scopes.size(); j++) {
                CaseScope first = scopes.get(i), second = scopes.get(j);
                List<ComparisonSignal> signals = new ArrayList<>();
                exact.forEach((key, records) -> {
                    String label = key.substring(key.indexOf(':') + 1);
                    if (label.startsWith("wifi:")) label = "Wi-Fi BSSID " + label.substring(5);
                    addIfShared(signals, first.id(), second.id(), caseByRecord, records.values(),
                            "EXACT_IDENTIFIER", label, CorrelationEngine.VERIFIED,
                            "The same identifier is recorded in both cases.");
                });
                identity.forEach((key, records) -> addIfShared(signals, first.id(), second.id(), caseByRecord, records.values(),
                        "POSSIBLE_IDENTITY", key, CorrelationEngine.INFERRED,
                        "Two matching identifiers occur together in contact or account records from both cases."));
                addIfShared(signals, first.id(), second.id(), caseByRecord, crossCaseCorroboration(corroborated, caseByRecord, first.id(), second.id()),
                        "CORROBORATED_COMMUNICATION", "Matching communication records", CorrelationEngine.INFERRED,
                        "Both cases have records with matching normalized participants and content or call duration within two minutes.");
                results.add(new Comparison(first, second, recordsByCase.getOrDefault(first.id(), 0L),
                        recordsByCase.getOrDefault(second.id(), 0L), signals.size(),
                        signals.stream().filter(signal -> signal.type().equals("EXACT_IDENTIFIER")).count(),
                        signals.stream().limit(MAX_SIGNALS).toList()));
            }
        }
        return List.copyOf(results);
    }

    private static List<Set<Long>> crossCaseCorroboration(List<Set<Long>> corroborated, Map<Long, Long> caseByRecord,
                                                          Long firstId, Long secondId) {
        return corroborated.stream().filter(ids -> ids.stream().anyMatch(id -> firstId.equals(caseByRecord.get(id)))
                && ids.stream().anyMatch(id -> secondId.equals(caseByRecord.get(id)))).toList();
    }

    private static void addIfShared(List<ComparisonSignal> signals, Long first, Long second, Map<Long, Long> caseByRecord,
                                    Collection<Set<Long>> evidence, String type, String label, String basis, String explanation) {
        Set<Long> firstIds = new TreeSet<>(), secondIds = new TreeSet<>();
        for (Set<Long> group : evidence) {
            for (long id : group) {
                Long caseId = caseByRecord.get(id);
                if (first.equals(caseId)) firstIds.add(id);
                if (second.equals(caseId)) secondIds.add(id);
            }
        }
        if (firstIds.isEmpty() || secondIds.isEmpty()) return;
        signals.add(new ComparisonSignal(type, label, basis, explanation, citations(firstIds), citations(secondIds)));
    }

    private static CitationGroup citations(Set<Long> ids) {
        return new CitationGroup(ids.size(), ids.stream().limit(MAX_CITATIONS_PER_CASE).toList());
    }
}
