package com.forensics.platform.service;

import com.forensics.platform.dto.CommunicationDtos.AnalysisRecord;
import com.forensics.platform.repository.CommunicationRepository.GraphRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CommunicationAnalysisTest {
    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    @Test
    void baselineDetectsIncreasesNewAndInactiveContactsAndDurationChanges() {
        var rows = new ArrayList<AnalysisRecord>();
        for (int i = 0; i < 6; i++) {
            rows.add(record(i + 1, i, i == 0 ? "reappears" : "regular", 30));
        }
        for (int i = 0; i < 8; i++) {
            rows.add(record(i + 10, 10, i == 0 ? "reappears" : "first-observed", 210));
        }
        var findings = CommunicationBehavior.compare(rows, START, START.plus(10, ChronoUnit.DAYS),
                START.plus(12, ChronoUnit.DAYS));
        assertThat(findings.sufficientData()).isTrue();
        assertThat(findings.findings()).extracting("type").contains(
                "ACTIVITY_INCREASE", "NEW_CONTACT", "REACTIVATED_CONTACT", "UNUSUAL_CALL_DURATION", "ACTIVE_HOUR");
        assertThat(findings.findings()).filteredOn(finding -> finding.type().equals("ACTIVITY_INCREASE")).singleElement()
                .satisfies(finding -> {
                    assertThat(finding.observedValue()).isEqualTo(4);
                    assertThat(finding.expectedBaseline()).isEqualTo(0.6);
                    assertThat(finding.evidenceIds()).containsExactly(10L, 11L, 12L, 13L, 14L, 15L, 16L, 17L);
                });
        assertThat(CommunicationBehavior.compare(rows.subList(0, 2), START, START.plus(10, ChronoUnit.DAYS),
                START.plus(12, ChronoUnit.DAYS)).sufficientData()).isFalse();
    }

    @Test
    void sharedContactConnectsDevicesAndRetainsFullPhoneIdentifier() {
        var graph = CorrelationEngine.communicationGraph(List.of(
                new GraphRecord(10, 1, "A", null, null, "+12 (555) 123-4567", "CALL", START, 12L),
                new GraphRecord(11, 2, "B", null, null, "+125551234567", "SMS", START, null)), 10, false);
        assertThat(graph.nodes()).hasSize(3);
        assertThat(graph.edges()).hasSize(2);
        assertThat(graph.sharedContacts()).singleElement().satisfies(contact -> {
            assertThat(contact.contact()).isEqualTo("+125551234567");
            assertThat(contact.deviceIds()).containsExactly(1L, 2L);
            assertThat(contact.evidenceIds()).containsExactly(10L, 11L);
        });
        assertThat(graph.nodes()).filteredOn(node -> node.type().equals("PHONE")).singleElement()
                .satisfies(node -> {
                    assertThat(node.degreeCentrality()).isEqualTo(1);
                    assertThat(node.betweennessCentrality()).isEqualTo(1);
                });
    }

    @Test
    void csvEscapesQuotedContentAndSpreadsheetFormulas() {
        assertThat(CommunicationService.csv("safe", "quoted \"value\"", " =SUM(1,2)", "+125551234567"))
                .isEqualTo("\"safe\",\"quoted \"\"value\"\"\",\"' =SUM(1,2)\",\"'+125551234567\"\r\n");
    }

    private static AnalysisRecord record(long id, int day, String contact, long duration) {
        return new AnalysisRecord(id, 1, START.plus(day, ChronoUnit.DAYS).plusSeconds(id), "OUTGOING",
                contact, "PHONE", duration, "CALL");
    }
}

