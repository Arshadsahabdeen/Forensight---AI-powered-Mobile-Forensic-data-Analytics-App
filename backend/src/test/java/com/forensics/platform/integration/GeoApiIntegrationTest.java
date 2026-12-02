package com.forensics.platform.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GeoApiIntegrationTest extends IntegrationTestSupport {
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void importedFixtureCoordinatesDriveEachAnalysisAndCsvWithCaseIsolation() throws Exception {
        String admin = admin();
        String investigator = investigator();
        long assigned = createCase(admin, "Aarav Sharma");
        long restricted = createCase(admin, "Someone Else");
        importSample(investigator, assigned, "device-a-android.xml");
        importSample(investigator, assigned, "device-b-iphone.xml");
        importSample(admin, restricted, "sample-basic.xml");
        String geo = "/api/v1/cases/" + assigned + "/geospatial";
        String restrictedGeo = "/api/v1/cases/" + restricted + "/geospatial";

        var page = body(mvc.perform(auth(get(geo + "/points").param("size", "1"), investigator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.items[0].latitude").value(12.9716))
                .andExpect(jsonPath("$.items[0].longitude").value(77.5946))
                .andExpect(jsonPath("$.items[0].timestamp").value("2026-07-14T05:25:00Z"))
                .andExpect(jsonPath("$.items[0].sourceRecordRef").isString()).andReturn());
        String device = page.path("items").get(0).path("deviceId").asText();
        long evidenceId = page.path("items").get(0).path("evidenceId").asLong();
        mvc.perform(auth(get("/api/v1/evidence/" + evidenceId), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.evidence.id").value(evidenceId));
        mvc.perform(auth(get(geo + "/points").param("deviceId", device)
                        .param("artifactType", "photo").param("startTime", "2026-07-14T05:30:00Z"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].artifactType").value("PHOTO"));
        mvc.perform(auth(get(geo + "/points").param("search", "%"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(auth(get(geo + "/movement").param("gapMinutes", "1"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.devices.length()").value(2))
                .andExpect(jsonPath("$.devices[0].segments[0].elapsedSeconds").value(430))
                .andExpect(jsonPath("$.devices[0].segments[0].gap").value(true));
        mvc.perform(auth(get(geo + "/clusters").param("minObservations", "2"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].observedDwellSeconds").value(430))
                .andExpect(jsonPath("$.items[0].evidenceIds[0]").value(evidenceId));
        mvc.perform(auth(get(geo + "/co-occurrences").param("page", "1").param("size", "1"), investigator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].explanation").isString());
        mvc.perform(auth(get(geo + "/analytics").param("minObservations", "2"), reviewer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.locationCount").value(3))
                .andExpect(jsonPath("$.deviceCount").value(2)).andExpect(jsonPath("$.clusterCount").value(1))
                .andExpect(jsonPath("$.coOccurrenceCount").value(2))
                .andExpect(jsonPath("$.byDay.2026-07-14").value(3));

        jdbc.update("update evidence set title = ? where id = ?", "=2+3", evidenceId);
        var downloaded = mvc.perform(auth(get(geo + "/export").param("deviceId", device), investigator))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(downloaded.getHeader("Content-Disposition")).contains("geospatial-observations.csv");
        assertThat(downloaded.getContentAsString().lines()).hasSize(3);
        assertThat(downloaded.getContentAsString()).contains("source_record_ref", "12.9716", "'=2+3").doesNotContain("12.9721");
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_log where case_id = ? and action = 'GEO_POINTS_EXPORTED' and success = true
                """, Long.class, assigned)).isEqualTo(1);

        mvc.perform(get(geo + "/points")).andExpect(status().isUnauthorized());
        mvc.perform(auth(get(restrictedGeo + "/movement"), investigator)).andExpect(status().isForbidden());
        mvc.perform(auth(get(restrictedGeo + "/points").param("deviceId", device), admin)).andExpect(status().isNotFound());
    }

    @Test
    void usesSeparateGpsTimestampAndPreservesMalformedTimeAndEmptySets() throws Exception {
        String admin = admin();
        long caseId = createCase(admin, "Aarav Sharma");
        String geo = "/api/v1/cases/" + caseId + "/geospatial";
        mvc.perform(auth(get(geo + "/analytics"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.locationCount").value(0)).andExpect(jsonPath("$.coOccurrenceCount").value(0));
        mvc.perform(auth(get(geo + "/points").param("startTime", "broken"), admin)).andExpect(status().isBadRequest());
        mvc.perform(auth(get(geo + "/points").param("startTime", "2026-07-15T00:00:00Z")
                .param("endTime", "2026-07-14T00:00:00Z"), admin)).andExpect(status().isBadRequest());
        mvc.perform(auth(get(geo + "/clusters").param("radiusMeters", "NaN"), admin)).andExpect(status().isBadRequest());
        mvc.perform(auth(get(geo + "/co-occurrences").param("size", "0"), admin)).andExpect(status().isBadRequest());

        importSample(admin, caseId, "device-a-android.xml");
        jdbc.update("""
                update evidence set location_event_time = ?, location_original_timestamp = ?,
                    location_original_timezone = '+02:00', location_timestamp_status = 'EXACT',
                    location_source = 'GPS', location_accuracy_meters = 6.5
                where artifact_type = 'PHOTO' and device_id in (select id from device where investigation_case_id = ?)
                """, Timestamp.from(Instant.parse("2026-08-02T13:00:00Z")), "2026-08-02T15:00:00+02:00", caseId);
        mvc.perform(auth(get(geo + "/points").param("startTime", "2026-08-02T13:00:00Z"), admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].timestamp").value("2026-08-02T13:00:00Z"))
                .andExpect(jsonPath("$.items[0].originalTimestamp").value("2026-08-02T15:00:00+02:00"))
                .andExpect(jsonPath("$.items[0].originalTimezone").value("+02:00"))
                .andExpect(jsonPath("$.items[0].source").value("GPS"))
                .andExpect(jsonPath("$.items[0].accuracyMeters").value(6.5));
        jdbc.update("""
                update evidence set location_event_time = null, location_original_timestamp = 'invalid GPS time',
                    location_timestamp_status = 'UNPARSEABLE'
                where artifact_type = 'PHOTO' and device_id in (select id from device where investigation_case_id = ?)
                """, caseId);
        var photo = body(mvc.perform(auth(get(geo + "/points").param("artifactType", "PHOTO"), admin))
                .andExpect(status().isOk()).andReturn()).path("items").get(0);
        assertThat(photo.path("timestamp").isNull()).isTrue();
        assertThat(photo.path("timestampStatus").asText()).isEqualTo("UNPARSEABLE");
        assertThat(photo.path("originalTimestamp").asText()).isEqualTo("invalid GPS time");
        mvc.perform(auth(get(geo + "/movement"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.devices[0].observations.length()").value(1));

        jdbc.update("""
                update evidence set latitude = 91
                where artifact_type = 'PHOTO' and device_id in (select id from device where investigation_case_id = ?)
                """, caseId);
        mvc.perform(auth(get(geo + "/points"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    private void importSample(String token, long caseId, String name) throws Exception {
        var imported = upload(token, caseId, name, sample(name));
        assertThat(imported.getResponse().getStatus()).isEqualTo(202);
        assertThat(body(imported).path("job").path("status").asText()).isEqualTo("SUCCEEDED");
    }
}
