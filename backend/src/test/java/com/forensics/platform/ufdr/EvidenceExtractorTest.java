package com.forensics.platform.ufdr;

import com.forensics.platform.entity.TimestampStatus;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvidenceExtractorTest {

    static Path sample(String name) {
        return Path.of("..", "datasets", "samples", name);
    }

    private static EvidenceExtractor.ExtractionResult extract(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path)) {
            return EvidenceExtractor.extract(XMLParser.parse(in));
        }
    }

    @Test
    void basicSampleYieldsExactlyTheFiveRecordsInTheFile() throws Exception {
        var result = extract(sample("sample-basic.xml"));

        // Regression: <message> body elements inside <sms> must not become extra (empty) SMS records.
        assertThat(result.records()).hasSize(5);
        assertThat(result.records()).extracting(EvidenceExtractor.ExtractedRecord::artifactType)
                .containsExactly("SMS", "SMS", "CONTACT", "CALL", "LOCATION");
        assertThat(result.records()).allSatisfy(record -> assertThat(record.sourceRecordRef()).startsWith("/UFDR/"));

        var firstSms = result.records().get(0);
        assertThat(firstSms.source()).isEqualTo("9876543210");
        assertThat(firstSms.target()).isEqualTo("9123456780");
        assertThat(firstSms.content()).isEqualTo("Where are you?");
        assertThat(firstSms.timestamp().instant()).isEqualTo(Instant.parse("2026-08-01T10:30:00Z"));
        assertThat(firstSms.sourceRecordRef()).isEqualTo("/UFDR/sms[1]");
        assertThat(result.records().get(1).sourceRecordRef()).isEqualTo("/UFDR/sms[2]");

        var contact = result.records().get(2);
        assertThat(contact.contactName()).isEqualTo("John Doe");
        assertThat(contact.phoneNumber()).isEqualTo("9876543210");

        var location = result.records().get(4);
        assertThat(location.latitude()).isEqualTo(11.0168);
        assertThat(location.location()).isEqualTo("Coimbatore");

        assertThat(result.device().imei()).isEqualTo("123456789012345");
        assertThat(result.device().model()).isEqualTo("Galaxy S24 Ultra");
    }

    @Test
    void timestampVariantsAndNestedMediaLocationAreHandled() throws Exception {
        var result = extract(sample("device-a-android.xml"));

        var statuses = result.records().stream().map(r -> r.timestamp().status()).toList();
        assertThat(statuses).contains(TimestampStatus.EXACT, TimestampStatus.ASSUMED_UTC, TimestampStatus.UNPARSEABLE, TimestampStatus.MISSING);

        var photo = result.records().stream().filter(r -> r.artifactType().equals("PHOTO")).findFirst().orElseThrow();
        assertThat(photo.title()).isEqualTo("IMG_20260714_1102.jpg");
        assertThat(photo.latitude()).isEqualTo(12.9719);
        // The photo's nested <location> must not be extracted as a separate LOCATION record.
        assertThat(result.records().stream().filter(r -> r.artifactType().equals("LOCATION"))).hasSize(1);

        var call = result.records().stream().filter(r -> r.artifactType().equals("CALL")).findFirst().orElseThrow();
        assertThat(call.title()).isEqualTo("Outgoing call (184 s)");
        assertThat(call.timestamp().instant()).isEqualTo(Instant.parse("2026-07-14T05:10:00Z"));
    }

    @Test
    void extractsPairedCoordinatesAndSeparateGpsTimestampFromMessage() throws Exception {
        var records = extractText("""
                <report xmlns:r="urn:test">
                  <r:telegramMessage sender="account-a" receiver="account-b">
                    <timestamp>2026-10-01T09:00:00+02:00</timestamp>
                    <body>Meet here</body>
                    <pin latitude="41.5" longitude="18.7" provider="GPS" accuracyMeters="5.2">
                      <timestamp>2026-10-01T08:57:00+02:00</timestamp>
                    </pin>
                  </r:telegramMessage>
                  <navigationEntry lat="96.5" lon="18.7"/>
                  <location><origin><lat>40</lat></origin><destination><lon>18</lon></destination></location>
                </report>
                """).records();
        var message = records.getFirst();
        assertThat(message.artifactType()).isEqualTo("CHAT");
        assertThat(message.applicationSource()).isEqualTo("Telegram");
        assertThat(message.source()).isEqualTo("account-a");
        assertThat(message.latitude()).isEqualTo(41.5);
        assertThat(message.longitude()).isEqualTo(18.7);
        assertThat(message.locationSource()).isEqualTo("GPS");
        assertThat(message.locationAccuracyMeters()).isEqualTo(5.2);
        assertThat(message.timestamp().instant()).isEqualTo(Instant.parse("2026-10-01T07:00:00Z"));
        assertThat(message.locationTimestamp().instant()).isEqualTo(Instant.parse("2026-10-01T06:57:00Z"));
        assertThat(records.subList(1, 3)).allSatisfy(record -> {
            assertThat(record.latitude()).isNull();
            assertThat(record.longitude()).isNull();
        });
    }

    @Test
    void extractsGroupMetadataAndStructuredCallDurationWithoutInventingDirection() throws Exception {
        var records = extractText("""
                <UFDR>
                  <chat app="WhatsApp" groupId="project-team">
                    <message><sender>author</sender><body>Hello</body></message>
                    <message><sender>peer</sender><body>Reply</body></message>
                  </chat>
                  <callLog><call direction="missed" durationSeconds="0" number="+1 202 555 0100"/></callLog>
                  <callRecord><duration>PT2M5S</duration></callRecord>
                </UFDR>
                """).records();
        assertThat(records).hasSize(4);
        assertThat(records.getFirst().applicationSource()).isEqualTo("WhatsApp");
        assertThat(records.getFirst().communicationGroup()).isEqualTo("project-team");
        assertThat(records.getFirst().sourceRecordRef()).isEqualTo("/UFDR/chat[1]/message[1]");
        assertThat(records.get(2).communicationDirection()).isEqualTo("missed");
        assertThat(records.get(2).callDurationSeconds()).isZero();
        assertThat(records.get(3).callDurationSeconds()).isEqualTo(125L);
        assertThat(records.get(3).communicationDirection()).isNull();
    }

    private static EvidenceExtractor.ExtractionResult extractText(String xml) throws Exception {
        return EvidenceExtractor.extract(XMLParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void doctypeAndExternalEntitiesAreRejected() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <UFDR><sms><message>&xxe;</message></sms></UFDR>
                """;
        assertThatThrownBy(() -> XMLParser.parse(new ByteArrayInputStream(xxe.getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(EvidenceFormatException.class)
                .hasMessageContaining("DOCTYPE");
    }

    @Test
    void malformedXmlReportsLocationWithoutContent() {
        String broken = "<UFDR><sms><message>secret text</sms></UFDR>";
        assertThatThrownBy(() -> XMLParser.parse(new ByteArrayInputStream(broken.getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(EvidenceFormatException.class)
                .hasMessageStartingWith("Malformed XML at line")
                .hasMessageNotContaining("secret");
    }

    @Test
    void formatDetectionChecksContentNotJustExtension() throws Exception {
        byte[] xml = "<?xml version=\"1.0\"?><UFDR/>".getBytes(StandardCharsets.UTF_8);
        byte[] zip = {0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0};
        assertThat(UFDRParser.detectFormat("a.xml", xml)).isNotNull();
        assertThat(UFDRParser.detectFormat("a.ufdr", zip)).isNotNull();
        assertThatThrownBy(() -> UFDRParser.detectFormat("a.xml", zip)).isInstanceOf(EvidenceFormatException.class);
        assertThatThrownBy(() -> UFDRParser.detectFormat("a.zip", xml)).isInstanceOf(EvidenceFormatException.class);
        assertThatThrownBy(() -> UFDRParser.detectFormat("a.exe", xml)).isInstanceOf(EvidenceFormatException.class);
    }
}
