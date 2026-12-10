package com.forensics.platform.dto;

import com.forensics.platform.entity.TimestampStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class ContradictionDtos {
    private ContradictionDtos() {}

    public enum Rule { LOCATION, CALL_DURATION }
    public enum Decision { INVESTIGATING, RESOLVED, DISMISSED }
    public enum Choice { FIRST_RECORD, SECOND_RECORD, NEITHER_CONFIRMED }

    public record Observation(
            Long id, Long deviceId, String deviceName, String artifactType,
            Long fileId, String recordRef, Instant eventTime, TimestampStatus timestampStatus,
            Instant locationTime, TimestampStatus locationTimestampStatus,
            Double latitude, Double longitude, Double accuracyMeters,
            String source, String target, String application, String direction, Long durationSeconds) {}

    public record Citation(long evidenceId, Long fileId, String recordRef, Instant recordedAt, String observation) {}

    public record Hypothesis(Choice choice, String explanation, List<Long> supportingEvidenceIds,
                             List<Long> conflictingEvidenceIds, String verificationStep) {}

    public record Finding(String key, Rule rule, long deviceId, String deviceName, String explanation,
                          List<Citation> citations, List<Hypothesis> hypotheses) {}

    public record Scan(int scannedRecords, int eligibleRecords, boolean recordLimitReached,
                       boolean findingLimitReached, List<Finding> findings) {}

    public record ReviewRequest(@NotNull Decision decision, Choice choice,
                                @NotBlank @Size(max = 2000) String note) {}

    public record Review(long id, Decision decision, Choice choice, String note, String reviewer, Instant reviewedAt) {}
}
