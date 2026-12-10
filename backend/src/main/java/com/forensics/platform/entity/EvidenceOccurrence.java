package com.forensics.platform.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "evidence_occurrence", uniqueConstraints = @UniqueConstraint(columnNames = {"file_id", "evidence_id"}))
public class EvidenceOccurrence {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long fileId;

    @Column(nullable = false)
    private Long evidenceId;

    @Column(length = 255)
    private String sourceRecordRef;

    @Column(length = 64)
    private String mediaSha256;

    @Column(nullable = false)
    private boolean mediaHashVerified;

    protected EvidenceOccurrence() {}

    public EvidenceOccurrence(Long fileId, Long evidenceId, String sourceRecordRef, String mediaSha256, boolean mediaHashVerified) {
        this.fileId = fileId;
        this.evidenceId = evidenceId;
        this.sourceRecordRef = sourceRecordRef;
        this.mediaSha256 = mediaSha256;
        this.mediaHashVerified = mediaHashVerified;
    }
}
