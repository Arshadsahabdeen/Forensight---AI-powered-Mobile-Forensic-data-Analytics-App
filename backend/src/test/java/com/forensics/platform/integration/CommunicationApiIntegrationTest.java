package com.forensics.platform.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CommunicationApiIntegrationTest extends IntegrationTestSupport {
    private static final AtomicReference<JsonNode> ANALYSIS_INPUT = new AtomicReference<>();
    private static final EmbeddedPostgres POSTGRES = postgres();
    private static final HttpServer ANALYSIS = analysis();

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        registry.add("app.ai.service-url", () -> "http://127.0.0.1:" + ANALYSIS.getAddress().getPort());
    }

    @AfterAll
    static void shutdown() throws IOException {
        ANALYSIS.stop(0);
        POSTGRES.close();
    }

    @Test
    void importedRecordsDriveFilteredStatsHeatmapGraphIncidentAndCsv() throws Exception {
        String admin = admin();
        String assigned = investigator();
        long caseId = createCase(admin, "Aarav Sharma");
        long otherCase = createCase(admin, "Another investigator");
        String route = route(caseId);
        importSample(assigned, caseId, "device-a-android.xml");
        importSample(assigned, caseId, "device-b-iphone.xml");
        importSample(admin, otherCase, "sample-basic.xml");

        mvc.perform(get(route + "/stats")).andExpect(status().isUnauthorized());
        mvc.perform(auth(get(route(otherCase) + "/stats"), assigned)).andExpect(status().isForbidden());
        mvc.perform(auth(get(route + "/stats"), reviewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(9)).andExpect(jsonPath("$.incoming").value(2))
                .andExpect(jsonPath("$.outgoing").value(1)).andExpect(jsonPath("$.missed").value(0))
                .andExpect(jsonPath("$.totalCallDurationSeconds").value(368));
        mvc.perform(auth(get(route + "/timeline").param("type", "call").param("direction", "outgoing"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(auth(get(route + "/contacts"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].count").isNumber());

        JsonNode page = body(mvc.perform(auth(get(route + "/records").param("dayOfWeek", "2").param("hour", "3")
                        .param("contact", "+91 (98450) 11223").param("from", "2026-07-14T03:42:00Z")
                        .param("to", "2026-07-14T04:00:00Z").param("size", "1"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(3)).andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].timestamp").value("2026-07-14T03:50:00Z"))
                .andExpect(jsonPath("$.content[0].originalReference").isString()).andReturn());
        long evidenceId = page.path("content").get(0).path("evidenceId").asLong();
        mvc.perform(auth(get("/api/v1/evidence/" + evidenceId), assigned)).andExpect(status().isOk());
        mvc.perform(auth(get(route + "/records").param("search", "%"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(auth(get(route + "/records").param("from", "malformed"), assigned)).andExpect(status().isBadRequest());
        mvc.perform(auth(get(route + "/records").param("hour", "24"), assigned)).andExpect(status().isBadRequest());
        mvc.perform(auth(get(route + "/stats").param("type", "non-existent"), assigned)).andExpect(status().isBadRequest());

        mvc.perform(auth(get(route + "/heatmap").param("type", "SMS"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].dayOfWeek").value(2)).andExpect(jsonPath("$[0].count").value(3));
        mvc.perform(auth(get(route + "/graph"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes.length()").isNumber()).andExpect(jsonPath("$.edges[0].evidenceIds[0]").isNumber())
                .andExpect(jsonPath("$.sharedContacts[0].deviceIds.length()").value(2));
        mvc.perform(auth(get(route + "/behavior"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sufficientData").value(false));
        mvc.perform(auth(get(route + "/incident").param("incident", "2026-07-14T04:00:00Z"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.before.total").value(3))
                .andExpect(jsonPath("$.after.total").isNumber()).andExpect(jsonPath("$.devices.length()").value(2))
                .andExpect(jsonPath("$.evidenceIds[0]").isNumber());

        var response = mvc.perform(auth(get(route + "/export").param("dayOfWeek", "2").param("hour", "3")
                        .param("type", "SMS"), assigned))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Content-Disposition")).contains("communication-case-");
        assertThat(response.getContentAsString()).contains("Pickup at 11").doesNotContain("Invoices ready");
        assertThat(response.getContentAsString().lines()).hasSize(4);

        jdbc.update("""
                UPDATE evidence SET communication_direction = NULL, call_duration_seconds = NULL
                WHERE artifact_type = 'CALL' AND device_id IN (SELECT id FROM device WHERE investigation_case_id = ?)
                """, caseId);
        mvc.perform(auth(get(route + "/stats").param("type", "CALL"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.totalCallDurationSeconds").value(368));
    }

    @Test
    void detectionRedactsSourceContentAndReviewSurvivesRepeatedAnalysis() throws Exception {
        String admin = admin();
        String assigned = investigator();
        long caseId = createCase(admin, "Aarav Sharma");
        long otherCase = createCase(admin, "Another investigator");
        String route = route(caseId);
        mvc.perform(auth(post(route + "/anomalies/detect"), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sufficientData").value(false));
        importSample(assigned, caseId, "device-a-android.xml");

        JsonNode run = body(mvc.perform(auth(post(route + "/anomalies/detect").param("baselineDays", "10"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.anomalies[0].status").value("NEW"))
                .andExpect(jsonPath("$.anomalies[0].evidenceIds[0]").isNumber()).andReturn());
        long id = run.path("anomalies").get(0).path("id").asLong();
        var transmitted = ANALYSIS_INPUT.get();
        assertThat(transmitted.path("baselineDays").asInt()).isEqualTo(10);
        assertThat(transmitted.path("records").get(0).path("timestamp").isTextual()).isTrue();
        assertThat(transmitted.toString()).contains("contact-").doesNotContain("Shipment", "sender", "content", "+919845011223");
        String patchBody = "{\"status\":\"RELEVANT\",\"notes\":\"Check the linked records\"}";
        mvc.perform(auth(patch(route + "/anomalies/" + id).contentType(MediaType.APPLICATION_JSON).content(patchBody), reviewer()))
                .andExpect(status().isForbidden());
        mvc.perform(auth(patch(route(otherCase) + "/anomalies/" + id).contentType(MediaType.APPLICATION_JSON).content(patchBody), admin))
                .andExpect(status().isNotFound());
        mvc.perform(auth(patch(route + "/anomalies/" + id).contentType(MediaType.APPLICATION_JSON).content(patchBody), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewedBy").value("investigator"))
                .andExpect(jsonPath("$.status").value("RELEVANT"));
        mvc.perform(auth(get(route + "/anomalies/" + id + "/reviews"), reviewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].previousStatus").value("NEW")).andExpect(jsonPath("$[0].status").value("RELEVANT"));
        mvc.perform(auth(post(route + "/anomalies/detect").param("baselineDays", "10"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.anomalies[0].id").value(id))
                .andExpect(jsonPath("$.anomalies[0].notes").value("Check the linked records"));
        mvc.perform(auth(get(route + "/anomalies").param("reviewedOnly", "true").param("type", "CALL"), assigned))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].status").value("RELEVANT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM communication_anomaly WHERE case_id = ?", Long.class, caseId))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE case_id = ? AND action = 'COMMUNICATION_ANOMALY_REVIEWED'", Long.class, caseId))
                .isEqualTo(1L);
    }

    @Test
    void dashboardUsesTheSameCommunicationTypesAndCaseScopeAsTheAnalytics() throws Exception {
        String administrator = admin();
        String assigned = investigator();
        long caseId = createCase(administrator, "Aarav Sharma");
        long foreignCase = createCase(administrator, "Another investigator");
        String dashboardPath = "/api/v1/dashboard";
        long before = body(mvc.perform(auth(get(dashboardPath), assigned)).andReturn())
                .at("/evidence/communicationRecords").asLong();
        importSample(assigned, caseId, "device-a-android.xml");
        importSample(administrator, foreignCase, "sample-basic.xml");
        jdbc.update("""
                UPDATE evidence SET artifact_type = 'TELEGRAM'
                WHERE artifact_type = 'PHOTO' AND device_id IN (SELECT id FROM device WHERE investigation_case_id = ?)
                """, caseId);
        long caseTotal = body(mvc.perform(auth(get(route(caseId) + "/stats"), assigned)).andReturn()).path("total").asLong();
        assertThat(caseTotal).isEqualTo(7);
        mvc.perform(auth(get(dashboardPath), assigned)).andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence.communicationRecords").value(before + caseTotal));
    }

    private static String route(long id) {
        return "/api/v1/cases/" + id + "/communications";
    }

    private void importSample(String token, long caseId, String name) throws Exception {
        assertThat(body(upload(token, caseId, name, sample(name))).path("job").path("status").asText()).isEqualTo("SUCCEEDED");
    }

    private static EmbeddedPostgres postgres() {
        try {
            return EmbeddedPostgres.builder().start();
        } catch (IOException error) {
            throw new IllegalStateException("Embedded PostgreSQL could not be started", error);
        }
    }

    private static HttpServer analysis() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/communication/anomalies", exchange -> {
                var request = new ObjectMapper().readTree(exchange.getRequestBody());
                ANALYSIS_INPUT.set(request);
                var record = java.util.stream.StreamSupport.stream(request.path("records").spliterator(), false)
                        .filter(row -> row.path("type").asText().equals("CALL")).findFirst().orElseThrow();
                byte[] response = """
                        {"method":"STATISTICAL","sufficientData":true,"anomalies":[{
                          "deviceId":%d,"type":"Elevated communication frequency","windowStart":"2026-07-14T00:00:00Z",
                          "windowEnd":"2026-07-15T00:00:00Z","score":0.9,"observedValue":40.0,"expectedBaseline":3.0,
                          "explanation":"Recorded activity increased.","evidenceIds":[%d]}]}
                        """.formatted(record.path("deviceId").asLong(), record.path("evidenceId").asLong())
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(response);
                }
            });
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Test anomaly service could not be started", error);
        }
    }
}

