package com.forensics.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forensics.platform.dto.CaseAnalysisResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InvestigationNarrativeServiceTest {
    @Test
    void sendsOnlyAggregateFactsAndResolvesReferencesLocally() throws Exception {
        var seen = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/narrative", exchange -> {
            try (exchange) {
                seen.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] reply = """
                        {"status":"GEMINI","points":[{"text":"Review the location observations.","refs":[5]}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var analysis = mock(CaseAnalysisService.class);
            var actor = mock(Authentication.class);
            when(analysis.analyze(1L, actor)).thenReturn(new CaseAnalysisResponse(
                    1, "PRIVATE-CASE", "Private name", Instant.parse("2026-11-24T12:30:00Z"),
                    8, 2, 2, "Confidential recovered message",
                    List.of(new CaseAnalysisResponse.Section("locations", "Location findings", "Private address",
                            List.of(new CaseAnalysisResponse.Item("A named contact", "12.12345 GPS", List.of(876L))))),
                    List.of("Unverified operator")
            ));
            var service = new InvestigationNarrativeService(mock(CaseAccessService.class), analysis,
                    mock(RelationshipGraphService.class), new ObjectMapper(), true,
                    "http://127.0.0.1:" + server.getAddress().getPort());

            var result = service.caseSummary(1L, actor);
            assertThat(result.status()).isEqualTo("GEMINI");
            assertThat(result.points()).singleElement().satisfies(point ->
                    assertThat(point.evidenceIds()).containsExactly(876L));
            assertThat(seen.get()).contains("LOCATION_OBSERVATIONS", "EVIDENCE_RECORDS")
                    .doesNotContain("PRIVATE-CASE", "Private name", "Confidential", "12.12345", "876", "2026-11-24");
        } finally {
            server.stop(0);
        }
    }
}
