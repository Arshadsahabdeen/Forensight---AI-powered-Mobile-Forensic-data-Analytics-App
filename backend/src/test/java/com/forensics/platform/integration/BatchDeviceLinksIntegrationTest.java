package com.forensics.platform.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BatchDeviceLinksIntegrationTest extends IntegrationTestSupport {
    @Test
    void comparesSixSelectionsWithProvenanceAndIndependentFailures() throws Exception {
        String token = admin();
        long caseId = createCase(token, "Aarav Sharma");
        byte[] image = bytes("identical synthetic image bytes");
        byte[] video = bytes("identical synthetic video bytes");
        String reportDigest = sha(bytes("unavailable media"));
        String contacts = contact("Shared contact", "+91 98765 43210", "shared@example.test");
        String chat = chat("+91 98765 43210", "919555500000@s.whatsapp.net", "Meet at six.");
        byte[] first = archive(report("Alpha handset", "123450000000001",
                contacts + chat + media("one.jpg", "files/one.jpg", "") + media("one.mp4", "files/one.mp4", "")
                + media("unavailable.jpg", "files/absent.jpg", reportDigest) + media("same.jpg", "files/same.jpg", "")),
                Map.of("files/one.jpg", image, "files/one.mp4", video, "files/same.jpg", bytes("different on Alpha")));
        byte[] second = archive(report("Bravo handset", "123450000000002",
                contacts + chat + media("renamed.jpg", "files/renamed.jpg", "") + media("renamed.mp4", "files/renamed.mp4", "")
                + media("copy.jpg", "files/missing.jpg", reportDigest) + media("same.jpg", "files/same.jpg", "")),
                Map.of("files/renamed.jpg", image, "files/renamed.mp4", video, "files/same.jpg", bytes("different on Bravo")));

        JsonNode alpha = submit(token, caseId, "alpha.ufdr", first, 202);
        JsonNode bravo = submit(token, caseId, "bravo.ufdr", second, 202);
        JsonNode isolated = submit(token, caseId, "isolated.ufdr", archive(report("Charlie handset", "123450000000003",
                contact("Unique", "+91 99999 11111", "unique@example.test")), Map.of()), 202);
        JsonNode secondAlpha = submit(token, caseId, "alpha-new.ufdr", archive(report("Alpha second export", "123450000000001",
                contacts + media("one.jpg", "files/one.jpg", sha(image))), Map.of()), 202);
        JsonNode broken = submit(token, caseId, "broken.ufdr", archive("<project><broken>", Map.of()), 202);
        JsonNode repeat = submit(token, caseId, "alpha-same.ufdr", first, 200);

        assertThat(alpha.path("deviceName").asText()).isEqualTo("Alpha handset");
        assertThat(bravo.path("deviceName").asText()).isEqualTo("Bravo handset");
        assertThat(id(repeat)).isEqualTo(id(alpha));
        assertThat(secondAlpha.path("recordsExtracted").asInt()).isZero();
        assertThat(secondAlpha.path("duplicatesSkipped").asInt()).isEqualTo(3);
        assertThat(secondAlpha.path("deviceId").asLong()).isEqualTo(alpha.path("deviceId").asLong());
        assertThat(broken.path("processingStatus").asText()).isEqualTo("FAILED");

        JsonNode result = body(mvc.perform(auth(get("/api/v1/cases/{id}/evidence-files/links", caseId)
                        .param("fileIds", ids(alpha, bravo, isolated, secondAlpha, broken, repeat)), token))
                .andExpect(status().isOk()).andReturn());
        assertThat(result.path("comparedDeviceIds")).hasSize(3);
        assertThat(result.path("excludedFileIds").get(0).asLong()).isEqualTo(id(broken));
        assertThat(result.path("pairs")).hasSize(1);
        JsonNode pair = result.path("pairs").get(0);
        assertThat(pair.findValuesAsText("kind")).containsExactly("PHONE", "EMAIL", "MESSAGE", "IMAGE_BYTES",
                "VIDEO_BYTES", "REPORTED_IMAGE_HASH");
        JsonNode imageGroup = pair.path("groups").get(3);
        assertThat(imageGroup.path("count").asInt()).isOne();
        JsonNode examples = imageGroup.path("examples").get(0);
        assertThat(examples.path("detail").asText()).isEqualTo(sha(image));
        assertThat(examples.path("first").path("fileId").asLong()).isEqualTo(id(alpha));
        assertThat(examples.path("second").path("fileId").asLong()).isEqualTo(id(bravo));
        mvc.perform(auth(get("/api/v1/evidence/{id}", examples.path("second").path("evidenceId").asLong()), token))
                .andExpect(status().isOk());

        // The comparison only uses selected extractions, including records deduplicated to a previous extraction.
        JsonNode newerOnly = body(mvc.perform(auth(get("/api/v1/cases/{id}/evidence-files/links", caseId)
                        .param("fileIds", ids(secondAlpha, bravo)), token))
                .andExpect(status().isOk()).andReturn());
        assertThat(newerOnly.findValuesAsText("kind")).containsExactly("PHONE", "EMAIL", "REPORTED_IMAGE_HASH");
        assertThat(newerOnly.findValue("sourceRecordRef").asText()).contains("/phone[1]");
        assertThat(newerOnly.findValue("first").path("fileId").asLong()).isEqualTo(id(secondAlpha));
        JsonNode unrelated = body(mvc.perform(auth(get("/api/v1/cases/{id}/evidence-files/links", caseId)
                        .param("fileIds", ids(alpha, isolated)), token))
                .andExpect(status().isOk()).andReturn());
        assertThat(unrelated.path("pairs")).isEmpty();

        long otherCase = createCase(token, "Aarav Sharma");
        mvc.perform(auth(get("/api/v1/cases/{id}/evidence-files/links", otherCase)
                        .param("fileIds", ids(alpha, bravo)), token)).andExpect(status().isNotFound());
        mvc.perform(auth(get("/api/v1/cases/{id}/evidence-files/links", caseId)
                        .param("fileIds", ids(alpha, bravo)), otherInvestigator())).andExpect(status().isForbidden());
    }

    private JsonNode submit(String token, long caseId, String name, byte[] archive, int statusCode) throws Exception {
        var file = new MockMultipartFile("file", name, "application/octet-stream", archive);
        return body(mvc.perform(auth(multipart("/api/v1/cases/{id}/evidence-files", caseId).file(file)
                        .param("reuseExisting", "true"), token))
                .andExpect(status().is(statusCode)).andReturn()).path("file");
    }

    private static long id(JsonNode file) {
        return file.path("id").asLong();
    }

    private static String ids(JsonNode... files) {
        return java.util.Arrays.stream(files).map(file -> Long.toString(id(file))).collect(java.util.stream.Collectors.joining(","));
    }

    private static String report(String name, String imei, String items) {
        return """
                <project xmlns="http://www.cellebrite.com/PhysicalAnalyzer">
                  <metadata section="DeviceInfo"><item name="DeviceName">%s</item><item name="IMEI">%s</item>
                    <item name="Manufacturer">Fixture manufacturer</item><item name="Model">Fixture model</item>
                    <item name="OS">Android</item></metadata><decodedData>%s</decodedData>
                </project>
                """.formatted(name, imei, items);
    }

    private static String contact(String name, String number, String email) {
        return """
                <model type="Contact"><field name="Name"><value>%s</value></field><modelField name="Entries">
                  <model type="PhoneNumber"><field name="Value"><value>%s</value></field></model>
                  <model type="EmailAddress"><field name="Value"><value>%s</value></field></model>
                </modelField></model>
                """.formatted(name, number, email);
    }

    private static String chat(String sender, String recipient, String body) {
        return """
                <model type="Chat"><field name="Source"><value>WhatsApp</value></field>
                  <modelField name="Messages"><model type="InstantMessage">
                    <modelField name="From"><model type="Party"><field name="Identifier"><value>%s</value></field></model></modelField>
                    <modelField name="To"><model type="Party"><field name="Identifier"><value>%s</value></field></model></modelField>
                    <field name="TimeStamp"><value>2026-06-10T04:30:00Z</value></field>
                    <field name="Body"><value>%s</value></field>
                  </model></modelField></model>
                """.formatted(sender, recipient, body);
    }

    private static String media(String name, String path, String digest) {
        return """
                <file name="%s"><metadata section="File"><item name="Local Path">%s</item>
                  <item name="SHA-256">%s</item></metadata></file>
                """.formatted(name, path, digest);
    }

    private static byte[] archive(String xml, Map<String, byte[]> attachments) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("report.xml"));
            zip.write(bytes(xml));
            zip.closeEntry();
            for (var attachment : attachments.entrySet()) {
                zip.putNextEntry(new ZipEntry(attachment.getKey()));
                zip.write(attachment.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
