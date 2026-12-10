package com.forensics.platform.entity;

import com.forensics.platform.dto.ContradictionDtos.Choice;
import com.forensics.platform.dto.ContradictionDtos.Decision;
import jakarta.persistence.*;
import lombok.Getter;

import java.time.Instant;

@Entity
@Getter
@Table(name = "contradiction_review", indexes = {
        @Index(name = "idx_contradiction_review_finding", columnList = "case_id, finding_key, id")
})
public class ContradictionReview {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "case_id", nullable = false)
    private InvestigationCase investigationCase;

    @Column(name = "finding_key", nullable = false, length = 64)
    private String findingKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Decision decision;

    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private Choice choice;

    @Column(nullable = false, length = 2000)
    private String note;

    @Column(nullable = false, length = 255)
    private String reviewer;

    @Column(nullable = false)
    private Instant reviewedAt;

    protected ContradictionReview() {}

    public ContradictionReview(InvestigationCase investigationCase, String findingKey, Decision decision,
                               Choice choice, String note, String reviewer) {
        this.investigationCase = investigationCase;
        this.findingKey = findingKey;
        this.decision = decision;
        this.choice = choice;
        this.note = note.strip();
        this.reviewer = reviewer;
        this.reviewedAt = Instant.now();
    }
}
