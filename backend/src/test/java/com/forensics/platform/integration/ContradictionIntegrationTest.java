package com.forensics.platform.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ContradictionIntegrationTest extends IntegrationTestSupport {
    @Test
    void importRescanCiteAndReviewBothConflictsUnderCasePermissions() throws Exception {
        String admin = admin();
        String investigator = investigator();
        String reviewer = reviewer();
        long caseId = createCase(admin, "Aarav Sharma");
        long otherCase = createCase(admin, "Maya Khan");
        String url = "/api/v1/cases/" + caseId + "/contradictions";
        String otherUrl = "/api/v1/cases/" + otherCase + "/contradictions";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(auth(get(otherUrl), investigator)).andExpect(status().isForbidden());
        mvc.perform(auth(get(url), investigator)).andExpect(status().isOk())
                .andExpect(jsonPath("$.findings").isEmpty());

        assertThat(upload(investigator, caseId, "contradiction-handset.xml", sample("contradiction-handset.xml"))
                .getResponse().getStatus()).isEqualTo(202);
        JsonNode findings = body(mvc.perform(auth(get(url), investigator)).andExpect(status().isOk())
                .andExpect(jsonPath("$.eligibleRecords").value(4))
                .andExpect(jsonPath("$.findings.length()").value(2))
                .andExpect(jsonPath("$.findings[0].rule").value("LOCATION"))
                .andExpect(jsonPath("$.findings[1].rule").value("CALL_DURATION")).andReturn()).path("findings");
        for (JsonNode finding : findings) {
            long first = finding.path("citations").get(0).path("evidenceId").asLong();
            long second = finding.path("citations").get(1).path("evidenceId").asLong();
            assertThat(first).isPositive().isNotEqualTo(second);
            assertThat(finding.path("citations").get(0).path("fileId").asLong()).isPositive();
            assertThat(finding.path("citations").get(0).path("recordRef").asText()).isNotBlank();
            assertThat(finding.path("hypotheses").get(0).path("supportingEvidenceIds").get(0).asLong()).isEqualTo(first);
            assertThat(finding.path("hypotheses").get(0).path("conflictingEvidenceIds").get(0).asLong()).isEqualTo(second);
        }
        String key = findings.get(0).path("key").asText();
        String reviews = url + "/" + key + "/reviews";
        String note = """
                {"decision":"INVESTIGATING","choice":"NEITHER_CONFIRMED","note":"Check both original timestamps."}
                """;
        mvc.perform(auth(get(url), reviewer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[0].key").value(key));
        submit(reviewer, reviews, note).andExpect(status().isForbidden());
        submit(investigator, otherUrl + "/" + key + "/reviews", note).andExpect(status().isForbidden());
        submit(admin, otherUrl + "/" + key + "/reviews", note).andExpect(status().isConflict());
        submit(investigator, reviews, """
                {"decision":"RESOLVED","choice":"NEITHER_CONFIRMED","note":"Invalid choice"}
                """).andExpect(status().isBadRequest());
        submit(investigator, reviews, """
                {"decision":"INVESTIGATING","note":" "}
                """).andExpect(status().isBadRequest());
        submit(investigator, reviews, note).andExpect(status().isCreated())
                .andExpect(jsonPath("$.reviewer").value("investigator"));
        submit(investigator, reviews, """
                {"decision":"RESOLVED","choice":"FIRST_RECORD","note":"Matched timestamp in the native record."}
                """).andExpect(status().isCreated());
        mvc.perform(auth(get(reviews), reviewer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].decision").value("RESOLVED"))
                .andExpect(jsonPath("$.items[1].decision").value("INVESTIGATING"));
        mvc.perform(auth(get(otherUrl + "/" + key + "/reviews"), reviewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    private ResultActions submit(String token, String path, String request) throws Exception {
        return mvc.perform(auth(post(path).contentType(MediaType.APPLICATION_JSON).content(request), token));
    }
}
