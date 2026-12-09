package com.forensics.platform.service;

import com.forensics.platform.dto.EvidenceDtos.RelatedEvidenceResponse;
import com.forensics.platform.dto.RelationshipGraphDto;
import com.forensics.platform.dto.RelationshipGraphDto.CaseScope;
import com.forensics.platform.entity.Evidence;
import com.forensics.platform.entity.InvestigationCase;
import com.forensics.platform.mapper.EvidenceMapper;
import com.forensics.platform.repository.CaseRepository;
import com.forensics.platform.repository.EvidenceRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Case-scoped access to the {@link CorrelationEngine}.
 */
@Service
public class RelationshipGraphService {

    private static final int MAX_RELATED = 50;
    private static final int MAX_COMPARISON_RECORDS = 2_500;
    private static final int MAX_DISCOVERY_CASES = 24;
    private static final int MAX_DISCOVERY_RECORDS = 12_000;

    private final EvidenceRepository evidenceRepository;
    private final CaseRepository caseRepository;
    private final CaseAccessService caseAccessService;

    public RelationshipGraphService(EvidenceRepository evidenceRepository, CaseRepository caseRepository, CaseAccessService caseAccessService) {
        this.evidenceRepository = evidenceRepository;
        this.caseRepository = caseRepository;
        this.caseAccessService = caseAccessService;
    }

    @Transactional(readOnly = true)
    public RelationshipGraphDto buildCaseGraph(Long caseId, List<Long> compareCaseIds, Long deviceId, boolean includeEvents, int windowMinutes,
                                               int maxEntities, Authentication authentication) {
        if (compareCaseIds != null && compareCaseIds.size() > 9) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select at most nine comparison cases");
        }
        var cases = new LinkedHashSet<Long>();
        cases.add(caseId);
        if (compareCaseIds != null) {
            cases.addAll(compareCaseIds);
        }
        List<CaseScope> scopes = new ArrayList<>();
        for (Long selectedCase : cases) {
            if (selectedCase == null || selectedCase <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid case ID");
            }
            var investigation = caseAccessService.requireViewable(selectedCase, authentication);
            scopes.add(scope(investigation));
        }
        if (windowMinutes < 0 || windowMinutes > 24 * 60) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "windowMinutes must be between 0 and 1440");
        }
        if (maxEntities < 10 || maxEntities > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "maxEntities must be between 10 and 2000");
        }
        if (cases.size() > 1 && deviceId != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select all devices when comparing cases");
        }
        if (cases.size() > 1 && evidenceRepository.countForCases(cases) > MAX_COMPARISON_RECORDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cross-case comparison supports up to 2500 evidence records");
        }
        List<Evidence> evidence = new ArrayList<>();
        for (Long selectedCase : cases) {
            evidence.addAll(evidenceRepository.findAllForCase(selectedCase));
        }
        if (deviceId != null) {
            evidence = evidence.stream().filter(e -> Objects.equals(e.getDevice().getId(), deviceId)).toList();
        }
        evidence = evidence.stream().sorted(Comparator.comparing(Evidence::getId)).toList();
        return CorrelationEngine.build(evidence, new CorrelationEngine.Options(caseId, deviceId, includeEvents,
                Duration.ofMinutes(windowMinutes), maxEntities), scopes);
    }

    @Transactional(readOnly = true)
    public RelationshipGraphDto.Discovery discover(Long caseId, Authentication authentication) {
        CaseScope primary = scope(caseAccessService.requireViewable(caseId, authentication));
        var candidates = caseRepository.findAll((root, query, cb) -> cb.and(cb.notEqual(root.get("id"), caseId),
                        caseAccessService.restrictToViewableCases(root, cb, authentication)),
                PageRequest.of(0, MAX_DISCOVERY_CASES, Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id"))));
        long count = evidenceRepository.countForCases(List.of(caseId));
        if (candidates.isEmpty() || count > MAX_COMPARISON_RECORDS) {
            return new RelationshipGraphDto.Discovery(candidates.getTotalElements(), 0, !candidates.isEmpty(), List.of());
        }
        List<Evidence> primaryRecords = evidenceRepository.findAllForCase(caseId);
        var matches = new ArrayList<RelationshipGraphDto.RelatedCase>();
        int scanned = 0;
        long recordsExamined = 0;
        for (var candidate : candidates) {
            long candidateCount = evidenceRepository.countForCases(List.of(candidate.getId()));
            long pairSize = primaryRecords.size() + candidateCount;
            if (pairSize > MAX_COMPARISON_RECORDS || recordsExamined + pairSize > MAX_DISCOVERY_RECORDS) continue;
            var records = new ArrayList<>(primaryRecords);
            records.addAll(evidenceRepository.findAllForCase(candidate.getId()));
            if (records.size() > MAX_COMPARISON_RECORDS || recordsExamined + records.size() > MAX_DISCOVERY_RECORDS) continue;
            records.sort(Comparator.comparing(Evidence::getId));
            var pair = CorrelationEngine.build(records,
                    new CorrelationEngine.Options(caseId, null, false, Duration.ZERO, 10),
                    List.of(primary, scope(candidate))).comparisons().getFirst();
            scanned++;
            recordsExamined += records.size();
            if (pair.totalSignals() > 0) {
                matches.add(new RelationshipGraphDto.RelatedCase(pair.second(), pair.totalSignals(), pair.exactSignals(),
                        pair.signals().stream().limit(3).map(RelationshipGraphDto.ComparisonSignal::label).toList()));
            }
        }
        matches.sort(Comparator.comparingLong(RelationshipGraphDto.RelatedCase::exactSignals).reversed()
                .thenComparing(Comparator.comparingInt(RelationshipGraphDto.RelatedCase::totalSignals).reversed())
                .thenComparing(match -> match.investigation().caseNumber()));
        return new RelationshipGraphDto.Discovery(candidates.getTotalElements(), scanned, scanned < candidates.getTotalElements(), matches);
    }

    private static CaseScope scope(InvestigationCase investigation) {
        return new CaseScope(investigation.getId(), investigation.getCaseNumber(), investigation.getTitle());
    }

    /**
     * Records in the same case that share an identifier, name or location with {@code evidence},
     * or that appear to be the same communication captured on another device.
     */
    @Transactional(readOnly = true)
    public List<RelatedEvidenceResponse> relatedRecords(Evidence evidence) {
        Long caseId = evidence.getDevice().getInvestigationCase().getId();
        List<CorrelationEngine.Identifier> mine = CorrelationEngine.allIdentifiers(evidence);
        String corroboration = CorrelationEngine.corroborationKey(evidence);

        record Candidate(Evidence evidence, String type, String basis, String reason, int score) {}
        List<Candidate> candidates = new ArrayList<>();

        for (Evidence other : evidenceRepository.findAllForCase(caseId)) {
            if (other.getId().equals(evidence.getId())) {
                continue;
            }
            String otherCorroboration = CorrelationEngine.corroborationKey(other);
            if (corroboration != null && corroboration.equals(otherCorroboration)
                    && !Objects.equals(other.getDevice().getId(), evidence.getDevice().getId())
                    && Duration.between(evidence.getEventTime(), other.getEventTime()).abs().toMinutes() <= 2) {
                candidates.add(new Candidate(other, "SAME_COMMUNICATION_OTHER_DEVICE", CorrelationEngine.INFERRED,
                        "Same participants and content within 2 minutes on " + CorrelationEngine.deviceLabel(other.getDevice())
                                + "; likely the same communication seen from the other device.", 100));
                continue;
            }

            Map<String, CorrelationEngine.Identifier> theirs = new LinkedHashMap<>();
            for (CorrelationEngine.Identifier id : CorrelationEngine.allIdentifiers(other)) {
                theirs.putIfAbsent(id.key(), id);
            }
            List<String> verified = new ArrayList<>();
            List<String> normalized = new ArrayList<>();
            String firstType = null;
            for (CorrelationEngine.Identifier id : mine) {
                CorrelationEngine.Identifier match = theirs.get(id.key());
                if (match == null) {
                    continue;
                }
                if (firstType == null) {
                    firstType = "SHARED_" + id.type();
                }
                if (match.raw().equalsIgnoreCase(id.raw())) {
                    verified.add(id.raw());
                } else {
                    normalized.add(id.raw() + " ≈ " + match.raw());
                }
            }
            if (verified.isEmpty() && normalized.isEmpty()) {
                continue;
            }
            String basis = verified.isEmpty() ? CorrelationEngine.INFERRED : CorrelationEngine.VERIFIED;
            StringBuilder reason = new StringBuilder();
            if (!verified.isEmpty()) {
                reason.append("Both records contain ").append(String.join(", ", verified)).append(".");
            }
            if (!normalized.isEmpty()) {
                if (!reason.isEmpty()) {
                    reason.append(' ');
                }
                reason.append("Matched after normalizing phone formats: ").append(String.join(", ", normalized)).append(".");
            }
            candidates.add(new Candidate(other, firstType, basis, reason.toString(), 10 * (verified.size() + normalized.size())));
        }

        Comparator<Candidate> byTimeGap = Comparator.comparingLong(c -> gapSeconds(evidence, c.evidence()));
        return candidates.stream()
                .sorted(Comparator.comparingInt((Candidate c) -> -c.score()).thenComparing(byTimeGap).thenComparing(c -> c.evidence().getId()))
                .limit(MAX_RELATED)
                .map(c -> new RelatedEvidenceResponse(c.evidence().getId(), c.type(), c.type(), c.basis(), c.reason(),
                        EvidenceMapper.toResponse(c.evidence())))
                .toList();
    }

    private static long gapSeconds(Evidence a, Evidence b) {
        if (a.getEventTime() == null || b.getEventTime() == null) {
            return Long.MAX_VALUE;
        }
        return Duration.between(a.getEventTime(), b.getEventTime()).abs().getSeconds();
    }
}
