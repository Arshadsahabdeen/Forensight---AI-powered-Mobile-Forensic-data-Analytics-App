package com.forensics.platform.service;

import com.forensics.platform.entity.EvidenceSourceFile;
import com.forensics.platform.entity.TimestampStatus;
import com.forensics.platform.repository.EvidenceRepository;
import com.forensics.platform.repository.EvidenceRepository.BatchRecord;
import com.forensics.platform.repository.EvidenceSourceFileRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.forensics.platform.ufdr.EvidenceExtractor.MAX_FIELD_LENGTH;

@Service
public class BatchDeviceLinks {
    private static final int MAX_FILES = 10;
    private static final int EXAMPLES_PER_TYPE = 4;
    private static final Pattern PHONE_INPUT = Pattern.compile("[+]?[0-9(). -]{7,30}");
    private static final Pattern PHONE_DIGITS = Pattern.compile("[0-9]{7,15}");
    private static final Pattern EMAIL = Pattern.compile("[a-z0-9.!#$%&'*+/=?^_{}|~-]+@[a-z0-9-]+(?:[.][a-z0-9-]+)+");
    private static final Pattern BSSID = Pattern.compile("[0-9a-f]{2}(?::[0-9a-f]{2}){5}");
    private static final Pattern WHATSAPP_GROUP = Pattern.compile("[0-9-]{5,40}@g[.]us");

    public enum Kind {
        PHONE, EMAIL, ACCOUNT, WHATSAPP_GROUP, MESSAGE, IMAGE_BYTES, VIDEO_BYTES,
        REPORTED_IMAGE_HASH, REPORTED_VIDEO_HASH, WIFI_BSSID
    }

    public record Citation(long fileId, long evidenceId, String sourceRecordRef) {}
    public record Match(String detail, Citation first, Citation second) {}
    public record Group(Kind kind, int count, List<Match> examples) {}
    public record Pair(long firstDeviceId, long secondDeviceId, List<Group> groups) {}
    public record Result(List<Long> comparedDeviceIds, List<Long> excludedFileIds, List<Pair> pairs) {}

    private record Signal(Kind kind, String value, String detail) {}
    private record Hit(Citation citation, boolean verified) {}
    private record DevicePair(long first, long second) {}
    private static final class Matches {
        private int count;
        private final List<Match> examples = new ArrayList<>();
    }

    private final EvidenceRepository evidence;
    private final EvidenceSourceFileRepository files;
    private final CaseAccessService access;

    public BatchDeviceLinks(EvidenceRepository evidence, EvidenceSourceFileRepository files, CaseAccessService access) {
        this.evidence = evidence;
        this.files = files;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public Result compare(Long caseId, List<Long> fileIds, Authentication actor) {
        access.requireViewable(caseId, actor);
        if (fileIds.isEmpty() || fileIds.size() > MAX_FILES || fileIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select one to ten evidence files.");
        }
        Set<Long> requested = new LinkedHashSet<>(fileIds);
        Map<Long, EvidenceSourceFile> byId = files.findByInvestigationCaseIdAndIdIn(caseId, requested)
                .stream().collect(Collectors.toMap(EvidenceSourceFile::getId, file -> file));
        if (byId.size() != requested.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "An evidence file was not found in this case.");
        }
        List<Long> included = new ArrayList<>();
        List<Long> excluded = new ArrayList<>();
        Set<Long> devices = new LinkedHashSet<>();
        for (Long id : requested) {
            var file = byId.get(id);
            if (file.getProcessingStatus() == EvidenceSourceFile.ProcessingStatus.PROCESSED && file.getDevice() != null
                    && file.getIntegrityStatus() != EvidenceSourceFile.IntegrityStatus.MISSING
                    && file.getIntegrityStatus() != EvidenceSourceFile.IntegrityStatus.MISMATCH) {
                included.add(id);
                devices.add(file.getDevice().getId());
            } else {
                excluded.add(id);
            }
        }
        if (devices.size() < 2) return new Result(List.copyOf(devices), excluded, List.of());

        Map<Signal, TreeMap<Long, Hit>> index = new LinkedHashMap<>();
        try (var rows = evidence.streamBatchRecords(included)) {
            rows.forEachOrdered(record -> indexRecord(index, record));
        }
        try (var rows = evidence.streamBatchDuplicates(included)) {
            rows.forEachOrdered(record -> indexRecord(index, record));
        }
        Map<DevicePair, Map<Kind, Matches>> pairs = new LinkedHashMap<>();
        index.forEach((signal, hits) -> {
            if (hits.size() < 2) return;
            hits.forEach((firstId, first) -> hits.tailMap(firstId, false).forEach((secondId, second) -> {
                Kind kind = signal.kind();
                if (!first.verified() || !second.verified()) {
                    if (kind == Kind.IMAGE_BYTES) kind = Kind.REPORTED_IMAGE_HASH;
                    if (kind == Kind.VIDEO_BYTES) kind = Kind.REPORTED_VIDEO_HASH;
                }
                Matches group = pairs.computeIfAbsent(new DevicePair(firstId, secondId), key -> new EnumMap<>(Kind.class))
                        .computeIfAbsent(kind, key -> new Matches());
                group.count++;
                if (group.examples.size() < EXAMPLES_PER_TYPE) {
                    group.examples.add(new Match(signal.detail(), first.citation(), second.citation()));
                }
            }));
        });
        List<Pair> results = pairs.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<DevicePair, ?> entry) -> entry.getKey().first())
                        .thenComparingLong(entry -> entry.getKey().second()))
                .map(entry -> new Pair(entry.getKey().first(), entry.getKey().second(), entry.getValue().entrySet().stream()
                        .map(group -> new Group(group.getKey(), group.getValue().count, group.getValue().examples)).toList()))
                .toList();
        return new Result(List.copyOf(devices), excluded, results);
    }

    private static void indexRecord(Map<Signal, TreeMap<Long, Hit>> index, BatchRecord record) {
        String type = record.getArtifactType();
        Hit hit = new Hit(new Citation(record.getFileId(), record.getEvidenceId(), record.getSourceRecordRef()), record.getMediaHashVerified());
        String app = application(record.getApplicationSource());
        String source = clean(record.getSource());
        String target = clean(record.getTarget());
        if ("PHOTO".equals(type) || "VIDEO".equals(type)) {
            add(index, record, hit, "PHOTO".equals(type) ? Kind.IMAGE_BYTES : Kind.VIDEO_BYTES,
                    record.getMediaSha256(), record.getMediaSha256());
            return;
        }
        if ("WIFI_LOCATION".equals(type)) {
            String network = source.replace('-', ':');
            if (BSSID.matcher(network).matches() && !Set.of("00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "02:00:00:00:00:00").contains(network)) {
                add(index, record, hit, Kind.WIFI_BSSID, network, network);
            }
            return;
        }
        for (String value : new String[]{source, target, clean(record.getPhoneNumber())}) {
            String number = phone(value);
            add(index, record, hit, Kind.PHONE, number, number);
        }
        for (String value : new String[]{source, target, "CONTACT".equals(type) ? clean(record.getContent()) : ""}) {
            if (EMAIL.matcher(value).matches() && !value.endsWith("@g.us") && !value.endsWith("@s.whatsapp.net") && !value.endsWith("@c.us")) {
                add(index, record, hit, Kind.EMAIL, value, value);
            }
        }
        if ("ACCOUNT".equals(type) && !app.isEmpty() && !source.isEmpty()) {
            add(index, record, hit, Kind.ACCOUNT, app + "|" + source, app + " · " + source);
        }
        if (!"CHAT".equals(type) && !"SMS".equals(type)) return;
        if ("SMS".equals(type)) app = "sms";
        if (app.isEmpty()) return;
        String group = clean(record.getCommunicationGroup());
        boolean whatsappGroup = "whatsapp".equals(app) && WHATSAPP_GROUP.matcher(group).matches();
        if (whatsappGroup) add(index, record, hit, Kind.WHATSAPP_GROUP, group, group);
        if (record.getTimestampStatus() != TimestampStatus.EXACT || record.getEventTime() == null
                || source.isEmpty() || (target.isEmpty() && !whatsappGroup) || record.getContent() == null
                || record.getContent().isBlank() || record.getContent().length() >= MAX_FIELD_LENGTH) return;
        String sender = participant(source);
        String recipient = whatsappGroup ? group : participant(target);
        String fingerprint = digest(String.join("\u001f", app, sender, recipient, record.getEventTime().toString(), record.getContent()));
        add(index, record, hit, Kind.MESSAGE, fingerprint,
                app + " · " + record.getEventTime() + " · " + sender + " → " + recipient);
    }

    private static void add(Map<Signal, TreeMap<Long, Hit>> index, BatchRecord record, Hit hit,
                            Kind kind, String value, String detail) {
        if (value == null) return;
        index.computeIfAbsent(new Signal(kind, value, detail), key -> new TreeMap<>())
                .merge(record.getDeviceId(), hit, (first, next) -> next.verified() && !first.verified() ? next : first);
    }

    private static String participant(String value) {
        String number = phone(value);
        if (number != null) return number;
        return value;
    }

    private static String phone(String value) {
        boolean whatsapp = value.endsWith("@s.whatsapp.net") || value.endsWith("@c.us");
        if (whatsapp) value = value.substring(0, value.indexOf('@'));
        if (!PHONE_INPUT.matcher(value).matches()) return null;
        String digits = value.replaceAll("[^0-9]", "");
        boolean international = whatsapp || value.startsWith("+") || digits.startsWith("00");
        if (!value.startsWith("+") && digits.startsWith("00")) digits = digits.substring(2);
        return PHONE_DIGITS.matcher(digits).matches() ? (international ? "+" : "") + digits : null;
    }

    private static String application(String value) {
        String app = clean(value);
        if (Set.of("whatsapp", "com.whatsapp").contains(app)) return "whatsapp";
        if (Set.of("whatsapp business", "com.whatsapp.w4b").contains(app)) return "whatsapp";
        return app;
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}
