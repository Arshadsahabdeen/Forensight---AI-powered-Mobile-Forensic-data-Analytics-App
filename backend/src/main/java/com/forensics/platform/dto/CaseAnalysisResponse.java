package com.forensics.platform.dto;

import java.time.Instant;
import java.util.List;

/** Case analysis produced locally from stored records and previously reviewed findings. */
public record CaseAnalysisResponse(long caseId, String caseNumber, String caseTitle, Instant generatedAt,
                                   int evidenceCount, int deviceCount, int fileCount, String summary,
                                   List<Section> sections, List<String> limitations) {
    public record Section(String id, String title, String description, List<Item> items) {}

    public record Item(String title, String detail, List<Long> evidenceIds, Long relatedCaseId, String shortDetail) {
        public Item(String title, String detail, List<Long> evidenceIds, Long relatedCaseId) {
            this(title, detail, evidenceIds, relatedCaseId, null);
        }

        public Item(String title, String detail, List<Long> evidenceIds) {
            this(title, detail, evidenceIds, null);
        }
    }
}
