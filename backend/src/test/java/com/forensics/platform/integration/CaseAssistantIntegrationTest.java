package com.forensics.platform.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CaseAssistantIntegrationTest extends IntegrationTestSupport {

    @Test
    void briefingCitesItsEvidenceAndComparesOnlyAccessibleCases() throws Exception {
        String admin = admin();
        String investigator = investigator();
        long activeCase = createCase(admin, "Aarav Sharma");
        long linkedCase = createCase(admin, "Aarav Sharma");
        long restrictedCase = createCase(admin, "Maya Khan");
        assertThat(upload(investigator, activeCase, "android.xml", fixture("Alpha", "12:00", "77.5946")).getResponse().getStatus()).isEqualTo(202);
        assertThat(upload(investigator, activeCase, "iphone.xml", fixture("Bravo", "12:07", "77.5949")).getResponse().getStatus()).isEqualTo(202);
        assertThat(upload(investigator, linkedCase, "comparison.xml", fixture("Alpha", "12:00", "77.5946")).getResponse().getStatus()).isEqualTo(202);
        assertThat(upload(admin, restrictedCase, "restricted.xml", fixture("Alpha", "12:00", "77.5946")).getResponse().getStatus()).isEqualTo(202);

        String assistant = "/api/v1/cases/" + activeCase + "/assistant";
        mvc.perform(get(assistant + "/analysis")).andExpect(status().isUnauthorized());
        mvc.perform(auth(get(assistant + "/narrative"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOCAL"));
        mvc.perform(auth(get("/api/v1/cases/" + restrictedCase + "/assistant/narrative"), investigator))
                .andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/v1/cases/" + restrictedCase + "/assistant/analysis"), investigator))
                .andExpect(status().isForbidden());
        JsonNode analysis = body(mvc.perform(auth(get(assistant + "/analysis"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deviceCount").value(2))
                .andExpect(jsonPath("$.fileCount").value(2)).andReturn());
        assertThat(items(analysis, "timing")).anyMatch(item -> item.path("title").asText().contains("Candidate window"));
        assertThat(items(analysis, "locations")).anyMatch(item -> item.path("title").asText().equals("Potential co-occurrence"));
        assertThat(items(analysis, "artifacts")).allMatch(item -> !item.path("evidenceIds").isEmpty());
        var comparisons = items(analysis, "related-cases");
        assertThat(comparisons).hasSize(1);
        assertThat(comparisons.getFirst().path("relatedCaseId").asLong()).isEqualTo(linkedCase);
        assertThat(comparisons.getFirst().path("evidenceIds").size()).isGreaterThanOrEqualTo(2);

        mvc.perform(auth(post(assistant).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"task\":\"ASK\",\"question\":\"Are any other cases linked by the evidence?\"}"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.engine").value("local-case-analysis"))
                .andExpect(jsonPath("$.statements[0].evidenceIds[1]").isNumber());
        mvc.perform(auth(post(assistant).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"task\":\"ASK\",\"question\":\"Who is the criminal?\"}"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.engine").value("local-case-analysis"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("independent corroboration")));
    }

    @Test
    void emptyCaseProvidesAnExplicitCoverageGap() throws Exception {
        String admin = admin();
        long id = createCase(admin, "Aarav Sharma");
        mvc.perform(auth(get("/api/v1/cases/" + id + "/assistant/analysis"), investigator()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.evidenceCount").value(0))
                .andExpect(jsonPath("$.summary").value(org.hamcrest.Matchers.containsString("no imported evidence")));
    }

    @Test
    void copilotChecksCaseAccessAndRateLimitsByAccountAcrossCases() throws Exception {
        String admin = admin();
        String investigator = investigator();
        long assigned = createCase(admin, "Aarav Sharma");
        long restricted = createCase(admin, "Maya Khan");
        byte[] evidence = new String(fixture("Alpha", "12:00", "77.5946"), StandardCharsets.UTF_8)
                .replace("12025550197", "12025550187").replace("12025550198", "12025550188")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(upload(investigator, assigned, "copilot.xml", evidence)
                .getResponse().getStatus()).isEqualTo(202);
        String endpoint = "/api/v1/cases/" + assigned + "/copilot";
        String otherEndpoint = "/api/v1/cases/" + restricted + "/copilot";
        String question = "{\"question\":\"What happened?\"}";

        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(question))
                .andExpect(status().isUnauthorized());
        mvc.perform(auth(post(otherEndpoint).contentType(MediaType.APPLICATION_JSON).content(question), investigator))
                .andExpect(status().isForbidden());
        String followUp = "{\"question\":\"Why?\",\"previousQuestions\":[\"What happened?\"]}";
        for (int i = 0; i < 5; i++) {
            mvc.perform(auth(post(endpoint).contentType(MediaType.APPLICATION_JSON)
                            .content(i == 0 ? question : followUp), investigator))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.engine").value("local-case-analysis"))
                    .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("Time to review\n")))
                    .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.not(
                            org.hamcrest.Matchers.containsString("Endpoint timestamp derivation"))))
                    .andExpect(jsonPath("$.statements[0].evidenceIds[0]").isNumber());
        }
        mvc.perform(auth(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(question), investigator))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Retry-After"));
        mvc.perform(auth(post(otherEndpoint).contentType(MediaType.APPLICATION_JSON).content(question), admin))
                .andExpect(status().isOk());
    }

    private static byte[] fixture(String name, String time, String longitude) {
        return """
                <UFDR>
                  <device><model>%s</model></device>
                  <sms><from>+12025550197</from><to>+12025550198</to>
                    <body>Assistant-only fixture check-in.</body><timestamp>2026-10-06T%s:00Z</timestamp></sms>
                  <location lat="12.9716" lon="%s" provider="GPS" timestamp="2026-10-06T%s:00Z"/>
                </UFDR>
                """.formatted(name, time, longitude, time).getBytes(StandardCharsets.UTF_8);
    }

    private static java.util.List<JsonNode> items(JsonNode analysis, String id) {
        var section = StreamSupport.stream(analysis.path("sections").spliterator(), false)
                .filter(row -> row.path("id").asText().equals(id)).findFirst().orElseThrow();
        return StreamSupport.stream(section.path("items").spliterator(), false).toList();
    }
}
