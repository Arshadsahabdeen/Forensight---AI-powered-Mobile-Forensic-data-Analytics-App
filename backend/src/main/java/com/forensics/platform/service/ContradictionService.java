package com.forensics.platform.service;

import com.forensics.platform.dto.ContradictionDtos.*;
import com.forensics.platform.entity.ContradictionReview;
import com.forensics.platform.repository.ContradictionReviewRepository;
import com.forensics.platform.repository.EvidenceRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ContradictionService {
    private final CaseAccessService access;
    private final EvidenceRepository evidence;
    private final ContradictionReviewRepository reviews;
    private final AuditService audit;

    public ContradictionService(CaseAccessService access, EvidenceRepository evidence,
                                ContradictionReviewRepository reviews, AuditService audit) {
        this.access = access;
        this.evidence = evidence;
        this.reviews = reviews;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Scan scan(long caseId, Authentication authentication) {
        access.requireViewable(caseId, authentication);
        return analyze(caseId);
    }

    @Transactional(readOnly = true)
    public Slice<Review> history(long caseId, String key, int page, Authentication authentication) {
        access.requireViewable(caseId, authentication);
        validateKey(key);
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid review page");
        return reviews.history(caseId, key, PageRequest.of(page, 20)).map(ContradictionService::toReview);
    }

    @Transactional
    public Review review(long caseId, String key, ReviewRequest request, Authentication authentication) {
        var investigationCase = access.requireEditable(caseId, authentication);
        validateKey(key);
        if (request.decision() == Decision.RESOLVED
                && (request.choice() == null || request.choice() == Choice.NEITHER_CONFIRMED)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a corroborated record to resolve this conflict");
        }
        if (analyze(caseId).findings().stream().noneMatch(finding -> finding.key().equals(key))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Finding is no longer in the current scan. Rescan the case.");
        }
        var saved = reviews.save(new ContradictionReview(investigationCase, key, request.decision(), request.choice(),
                request.note(), authentication.getName()));
        audit.record(AuditService.Entry.of(authentication.getName(), "CONTRADICTION_REVIEW_RECORDED",
                "Recorded contradiction review " + saved.getId() + " with decision " + saved.getDecision())
                .forCase(caseId).entity("CONTRADICTION", key));
        return toReview(saved);
    }

    private Scan analyze(long caseId) {
        return ContradictionEngine.scan(evidence.findForContradictionScan(caseId,
                PageRequest.of(0, ContradictionEngine.RECORD_LIMIT + 1)));
    }

    private static void validateKey(String key) {
        if (!key.matches("[0-9a-f]{64}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid finding key");
    }

    private static Review toReview(ContradictionReview row) {
        return new Review(row.getId(), row.getDecision(), row.getChoice(), row.getNote(), row.getReviewer(), row.getReviewedAt());
    }
}
