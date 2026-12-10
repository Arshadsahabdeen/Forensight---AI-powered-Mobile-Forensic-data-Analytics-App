package com.forensics.platform.service;

import com.forensics.platform.entity.Device;
import com.forensics.platform.entity.Evidence;
import com.forensics.platform.entity.EvidenceSourceFile;
import com.forensics.platform.entity.EvidenceOccurrence;
import jakarta.persistence.EntityManager;
import com.forensics.platform.entity.TimestampStatus;
import com.forensics.platform.repository.DeviceRepository;
import com.forensics.platform.repository.EvidenceRepository;
import com.forensics.platform.repository.EvidenceSourceFileRepository;
import com.forensics.platform.ufdr.EvidenceExtractor.ExtractedRecord;
import com.forensics.platform.ufdr.EvidenceExtractor.ExtractionResult;
import com.forensics.platform.ufdr.UFDRImportService;
import com.forensics.platform.ufdr.MediaFingerprints;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;

/**
 * Persists extracted records for one evidence file in a single transaction (all-or-nothing),
 * so a failed import never leaves partial evidence behind and can be retried safely.
 */
@Service
public class EvidenceImportService {

    private static final Set<TimestampStatus> TIMESTAMP_ISSUES =
            EnumSet.of(TimestampStatus.MISSING, TimestampStatus.UNPARSEABLE, TimestampStatus.ASSUMED_UTC, TimestampStatus.DATE_ONLY);

    private final EvidenceRepository evidenceRepository;
    private final EntityManager entityManager;
    private final DeviceRepository deviceRepository;
    private final EvidenceSourceFileRepository fileRepository;
    private final UFDRImportService deviceResolver;
    private final EvidenceNormalizationService normalizationService;

    public EvidenceImportService(EvidenceRepository evidenceRepository, EvidenceSourceFileRepository fileRepository,
                                 UFDRImportService deviceResolver, EvidenceNormalizationService normalizationService,
                                 DeviceRepository deviceRepository, EntityManager entityManager) {
        this.evidenceRepository = evidenceRepository;
        this.deviceRepository = deviceRepository;
        this.entityManager = entityManager;
        this.fileRepository = fileRepository;
        this.deviceResolver = deviceResolver;
        this.normalizationService = normalizationService;
    }

    public record ImportOutcome(Long deviceId, String deviceName, boolean deviceCreated, int recordsCreated,
                                int duplicatesSkipped, int timestampIssues, int recordsEnriched) {}

    @Transactional
    public ImportOutcome persist(Long fileId, ExtractionResult extraction, String actor, boolean reprocess,
                                 MediaFingerprints fingerprints) {
        EvidenceSourceFile file = fileRepository.findWithCaseById(fileId)
                .orElseThrow(() -> new IllegalStateException("Evidence file " + fileId + " not found"));

        UFDRImportService.Resolution resolution = reprocess
                ? new UFDRImportService.Resolution(file.getDevice(), false)
                : deviceResolver.resolve(file, extraction.device(), actor);
        if (resolution.device() == null) throw new IllegalStateException("Imported device no longer exists");
        Device device = deviceRepository.findLockedById(resolution.device().getId()).orElseThrow();
        file.setDevice(device);

        // Match previous parser output by original record position before checking deduplication.
        Map<String, Evidence> previousByReference = new HashMap<>();
        if (reprocess) {
            for (Evidence existing : evidenceRepository.findBySourceFileIdOrderById(fileId)) {
                previousByReference.putIfAbsent(existing.getSourceRecordRef(), existing);
            }
        }
        List<Evidence> enriched = new ArrayList<>();
        Map<String, EvidenceRepository.StoredRecordHash> storedRecords = new HashMap<>();
        for (var stored : evidenceRepository.findRecordHashesForDevice(device.getId())) {
            storedRecords.putIfAbsent(stored.getHash(), stored);
        }
        Set<String> existingHashes = new HashSet<>(storedRecords.keySet());
        Set<Long> duplicateIds = new HashSet<>();
        List<Evidence> toSave = new ArrayList<>();
        int duplicates = 0;
        int timestampIssues = 0;

        for (ExtractedRecord record : extraction.records()) {
            var fingerprint = fingerprints.get(record);
            String recordHash = recordHash(record, fingerprint == null ? null : fingerprint.sha256());
            Evidence previous = previousByReference.get(record.sourceRecordRef());
            if (previous != null && record.artifactType().equals(previous.getArtifactType())) {
                existingHashes.add(recordHash);
                boolean fieldsAdded = enrich(previous, record);
                if (applyMediaFingerprint(previous, fingerprint) || fieldsAdded) enriched.add(previous);
                continue;
            }
            if (!existingHashes.add(recordHash)) {
                var original = storedRecords.get(recordHash);
                if (!reprocess && original != null && !fileId.equals(original.getFileId()) && duplicateIds.add(original.getId())) {
                    entityManager.persist(new EvidenceOccurrence(fileId, original.getId(), record.sourceRecordRef(),
                            fingerprint == null ? null : fingerprint.sha256(), fingerprint != null && fingerprint.verified()));
                }
                duplicates++;
                continue;
            }
            Evidence evidence = new Evidence();
            evidence.setDevice(device);
            evidence.setSourceFile(file);
            evidence.setFileName(file.getOriginalFileName());
            evidence.setHashSha256(file.getSha256());
            evidence.setSourceRecordRef(record.sourceRecordRef());
            evidence.setRecordHash(recordHash);
            evidence.setArtifactType(record.artifactType());
            evidence.setTitle(record.title());
            evidence.setContent(record.content());
            evidence.setSource(record.source());
            evidence.setTarget(record.target());
            evidence.setPhoneNumber(record.phoneNumber());
            evidence.setContactName(record.contactName());
            evidence.setLocation(record.location());
            evidence.setLatitude(record.latitude());
            evidence.setLongitude(record.longitude());
            evidence.setEventTime(record.timestamp().instant());
            evidence.setOriginalTimestamp(truncate(record.timestamp().originalText(), 120));
            evidence.setOriginalTimezone(truncate(record.timestamp().originalTimezone(), 40));
            evidence.setTimestampStatus(record.timestamp().status());
            enrich(evidence, record);
            applyMediaFingerprint(evidence, fingerprint);
            if (TIMESTAMP_ISSUES.contains(record.timestamp().status())) {
                timestampIssues++;
            }
            toSave.add(evidence);
        }

        List<Evidence> saved = evidenceRepository.saveAll(toSave);
        normalizationService.normalizeEvidence(saved, file.getSourceFormat().name());
        normalizationService.normalizeEvidence(enriched, file.getSourceFormat().name());

        file.setRecordsExtracted((reprocess ? file.getRecordsExtracted() : 0) + saved.size());
        if (!reprocess) file.setDuplicatesSkipped(duplicates);
        file.setTimestampIssues((reprocess ? file.getTimestampIssues() : 0) + timestampIssues);
        file.setProcessingStatus(EvidenceSourceFile.ProcessingStatus.PROCESSED);

        return new ImportOutcome(device.getId(), device.getDeviceName(), resolution.created(), saved.size(),
                duplicates, timestampIssues, enriched.size());
    }

    private static boolean enrich(Evidence evidence, ExtractedRecord record) {
        boolean changed = false;
        if (evidence.getLatitude() == null && evidence.getLongitude() == null && record.latitude() != null) {
            evidence.setLatitude(record.latitude());
            evidence.setLongitude(record.longitude());
            changed = true;
        }
        if (java.util.Objects.equals(evidence.getLatitude(), record.latitude())
                && java.util.Objects.equals(evidence.getLongitude(), record.longitude())) {
            if (evidence.getLocationSource() == null && record.locationSource() != null) {
                evidence.setLocationSource(record.locationSource());
                changed = true;
            }
            if (evidence.getLocationAccuracyMeters() == null && record.locationAccuracyMeters() != null) {
                evidence.setLocationAccuracyMeters(record.locationAccuracyMeters());
                changed = true;
            }
            if (evidence.getLocationTimestampStatus() == null && record.locationTimestamp() != null) {
                var timestamp = record.locationTimestamp();
                evidence.setLocationTimestampStatus(timestamp.status());
                evidence.setLocationEventTime(timestamp.instant());
                evidence.setLocationOriginalTimestamp(truncate(timestamp.originalText(), 120));
                evidence.setLocationOriginalTimezone(truncate(timestamp.originalTimezone(), 40));
                changed = true;
            }
        }
        if (evidence.getApplicationSource() == null && record.applicationSource() != null) {
            evidence.setApplicationSource(record.applicationSource());
            changed = true;
        }
        if (evidence.getCommunicationDirection() == null && record.communicationDirection() != null) {
            evidence.setCommunicationDirection(record.communicationDirection());
            changed = true;
        }
        if (evidence.getCallDurationSeconds() == null && record.callDurationSeconds() != null) {
            evidence.setCallDurationSeconds(record.callDurationSeconds());
            changed = true;
        }
        if (evidence.getCommunicationGroup() == null && record.communicationGroup() != null) {
            evidence.setCommunicationGroup(record.communicationGroup());
            changed = true;
        }
        return changed;
    }

    /**
     * SHA-256 over the record's extracted fields and original timestamp text. The location inside the
     * source file is excluded so the same record arriving in a second extraction is recognised.
     */
    public static String recordHash(ExtractedRecord record) {
        return recordHash(record, null);
    }

    private static String recordHash(ExtractedRecord record, String mediaSha256) {
        StringBuilder canonical = new StringBuilder();
        for (Object value : new Object[]{
                record.artifactType(), record.title(), record.content(), record.source(), record.target(),
                record.phoneNumber(), record.contactName(), record.location(), record.latitude(), record.longitude(),
                record.timestamp().originalText(), record.timestamp().originalTimezone()
        }) {
            canonical.append(value == null ? "␀" : value.toString()).append('\u001f');
        }
        if (mediaSha256 != null) canonical.append(mediaSha256);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static boolean applyMediaFingerprint(Evidence evidence, MediaFingerprints.Fingerprint fingerprint) {
        if (fingerprint == null || evidence.isMediaHashVerified()
                || (evidence.getMediaSha256() != null && !fingerprint.verified())) return false;
        evidence.setMediaSha256(fingerprint.sha256());
        evidence.setMediaHashVerified(fingerprint.verified());
        return true;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
