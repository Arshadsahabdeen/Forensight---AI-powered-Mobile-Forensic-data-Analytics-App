package com.forensics.platform.service;

import com.forensics.platform.dto.IngestionDtos.CustodyEvent;
import com.forensics.platform.dto.IngestionDtos.EvidenceFileResponse;
import com.forensics.platform.dto.IngestionDtos.UploadResponse;
import com.forensics.platform.dto.IngestionDtos.VerificationResponse;
import com.forensics.platform.entity.Device;
import com.forensics.platform.entity.EvidenceSourceFile;
import com.forensics.platform.entity.InvestigationCase;
import com.forensics.platform.entity.ProcessingJob;
import com.forensics.platform.entity.ProcessingJobLog;
import com.forensics.platform.repository.AuditLogRepository;
import com.forensics.platform.repository.ProcessingJobLogRepository;
import com.forensics.platform.repository.DeviceRepository;
import com.forensics.platform.repository.EvidenceSourceFileRepository;
import com.forensics.platform.repository.ProcessingJobRepository;
import com.forensics.platform.ufdr.EvidenceFormatException;
import com.forensics.platform.ufdr.UFDRParser;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.zip.ZipFile;

@Service
public class EvidenceFileService {

    private static final String ENTITY = "EVIDENCE_FILE";
    private static final int MAX_PREVIEW_BYTES = 2 * 1024 * 1024;
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private final EvidenceSourceFileRepository fileRepository;
    private final com.forensics.platform.repository.CaseRepository caseRepository;
    private final ProcessingJobRepository jobRepository;
    private final DeviceRepository deviceRepository;
    private final AuditLogRepository auditLogRepository;
    private final EvidenceStorageService storageService;
    private final ProcessingJobService jobService;
    private final CaseAccessService caseAccessService;
    private final AuditService auditService;
    private final ProcessingJobLogRepository jobLogRepository;

    public EvidenceFileService(EvidenceSourceFileRepository fileRepository, ProcessingJobRepository jobRepository,
                               DeviceRepository deviceRepository, AuditLogRepository auditLogRepository,
                               EvidenceStorageService storageService, ProcessingJobService jobService,
                               CaseAccessService caseAccessService, AuditService auditService,
                               ProcessingJobLogRepository jobLogRepository, com.forensics.platform.repository.CaseRepository caseRepository) {
        this.fileRepository = fileRepository;
        this.caseRepository = caseRepository;
        this.jobLogRepository = jobLogRepository;
        this.jobRepository = jobRepository;
        this.deviceRepository = deviceRepository;
        this.auditLogRepository = auditLogRepository;
        this.storageService = storageService;
        this.jobService = jobService;
        this.caseAccessService = caseAccessService;
        this.auditService = auditService;
    }

    /**
     * Validates and stores an uploaded original file, then creates a queued processing job.
     * The caller submits the job after this transaction commits.
     */
    @Transactional
    public UploadResponse receive(Long caseId, Long deviceId, MultipartFile upload, boolean reuseExisting, Authentication authentication) {
        InvestigationCase investigationCase = caseAccessService.requireEditable(caseId, authentication);
        if (upload == null || upload.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a non-empty evidence file to upload");
        }
        if (upload.getSize() > storageService.maxBytes()) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "The uploaded file exceeds the maximum allowed size");
        }
        String originalName = sanitizeFileName(upload.getOriginalFilename());

        Device device = null;
        if (deviceId != null) {
            device = deviceRepository.findById(deviceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Device not found"));
            if (device.getInvestigationCase() == null || !Objects.equals(device.getInvestigationCase().getId(), caseId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The selected device does not belong to this case");
            }
        }

        EvidenceSourceFile.SourceFormat format;
        EvidenceStorageService.StoredFile stored;
        try (InputStream raw = upload.getInputStream(); BufferedInputStream input = new BufferedInputStream(raw)) {
            input.mark(16);
            byte[] header = input.readNBytes(8);
            input.reset();
            format = UFDRParser.detectFormat(originalName, header);
            stored = storageService.store(caseId, input, format == EvidenceSourceFile.SourceFormat.XML ? "xml" : format.name().toLowerCase(Locale.ROOT));
        } catch (EvidenceFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The upload could not be stored");
        }

        caseRepository.lockForEvidenceImport(caseId).orElseThrow();
        var duplicate = fileRepository.findByInvestigationCaseIdAndSha256(caseId, stored.sha256());
        if (duplicate.isPresent()) {
            EvidenceSourceFile existing = duplicate.get();
            if (reuseExisting && deviceId == null) {
                auditService.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_FILE_ACCESSED",
                        "Reused original file #" + existing.getId() + " for a batch import")
                        .forCase(caseId).entity(ENTITY, existing.getId()));
                return new UploadResponse(toResponse(existing), null, "Existing original reused.");
            }
            auditService.record(new AuditService.Entry(null, authentication.getName(), "EVIDENCE_FILE_DUPLICATE_REJECTED",
                    "Rejected re-upload of '" + originalName + "' (SHA-256 " + stored.sha256() + ") matching file #" + existing.getId(),
                    false, caseId, ENTITY, String.valueOf(existing.getId()), null));
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This exact file (SHA-256 " + stored.sha256()
                    + ") was already imported into this case as file #" + existing.getId() + " on " + existing.getImportedAt() + ".");
        }

        EvidenceSourceFile file = new EvidenceSourceFile();
        file.setInvestigationCase(investigationCase);
        file.setDevice(device);
        file.setOriginalFileName(originalName);
        file.setStorageKey(stored.storageKey());
        file.setContentType(truncate(upload.getContentType(), 120));
        file.setSourceFormat(format);
        file.setSizeBytes(stored.sizeBytes());
        file.setSha256(stored.sha256());
        file.setImportedBy(authentication.getName());
        file.setImportedAt(Instant.now());
        file = fileRepository.save(file);

        ProcessingJob job = new ProcessingJob();
        job.setInvestigationCase(investigationCase);
        job.setDevice(device);
        job.setEvidenceFile(file);
        job.setCreatedBy(authentication.getName());
        job.setStage("Queued");
        job = jobRepository.save(job);
        // Same transaction as the job row (the job is not visible to other transactions yet).
        jobLogRepository.save(new ProcessingJobLog(job.getId(), "INFO",
                "Received '" + originalName + "' (" + stored.sizeBytes() + " bytes, SHA-256 " + stored.sha256() + ")."));

        auditService.record(new AuditService.Entry(null, authentication.getName(), "EVIDENCE_FILE_RECEIVED",
                "Received evidence file '" + originalName + "' (" + format + ", " + stored.sizeBytes() + " bytes, SHA-256 " + stored.sha256() + ")",
                true, caseId, ENTITY, String.valueOf(file.getId()), null));

        return new UploadResponse(toResponse(file), jobService.toResponse(job), "File stored and queued for processing.");
    }

    @Transactional
    public UploadResponse reprocess(Long fileId, Authentication authentication) {
        EvidenceSourceFile file = fileRepository.findLockedById(fileId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Evidence file not found"));
        caseAccessService.assertCanEdit(file.getInvestigationCase(), authentication);
        if (file.getProcessingStatus() != EvidenceSourceFile.ProcessingStatus.PROCESSED || jobService.hasActiveJob(fileId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Reprocessing requires a processed evidence file with no active job");
        }
        ProcessingJob job = new ProcessingJob();
        job.setJobType(ProcessingJob.JobType.EVIDENCE_REPROCESS);
        job.setInvestigationCase(file.getInvestigationCase());
        job.setDevice(file.getDevice());
        job.setEvidenceFile(file);
        job.setCreatedBy(authentication.getName());
        job.setStage("Queued for analytical reprocessing");
        job = jobRepository.save(job);
        jobLogRepository.save(new ProcessingJobLog(job.getId(), "INFO", "Queued enrichment from the preserved original."));
        auditService.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_REPROCESS_QUEUED",
                "Analytical reprocessing requested for file #" + fileId)
                .forCase(file.getInvestigationCase().getId()).entity(ENTITY, fileId));
        return new UploadResponse(toResponse(file), jobService.toResponse(job), "Evidence reprocessing queued.");
    }

    @Transactional(readOnly = true)
    public List<EvidenceFileResponse> listForCase(Long caseId, Authentication authentication) {
        caseAccessService.requireViewable(caseId, authentication);
        return fileRepository.findByInvestigationCaseIdOrderByImportedAtDesc(caseId).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public EvidenceFileResponse get(Long fileId, Authentication authentication) {
        return toResponse(requireViewable(fileId, authentication));
    }

    /**
     * Recomputes the stored file's SHA-256 and compares it with the hash recorded at import.
     */
    @Transactional
    public VerificationResponse verify(Long fileId, Authentication authentication) {
        EvidenceSourceFile file = requireViewable(fileId, authentication);
        EvidenceSourceFile.IntegrityStatus status;
        String computed = null;
        String message;
        if (!storageService.exists(file.getStorageKey())) {
            status = EvidenceSourceFile.IntegrityStatus.MISSING;
            message = "The stored original file could not be found.";
        } else {
            try {
                computed = storageService.sha256(file.getStorageKey());
            } catch (IOException ex) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The stored file could not be read for verification");
            }
            if (computed.equals(file.getSha256())) {
                status = EvidenceSourceFile.IntegrityStatus.VERIFIED;
                message = "SHA-256 matches the value recorded at import.";
            } else {
                status = EvidenceSourceFile.IntegrityStatus.MISMATCH;
                message = "SHA-256 does NOT match the value recorded at import.";
            }
        }
        Instant now = Instant.now();
        file.setIntegrityStatus(status);
        file.setLastVerifiedAt(now);
        file.setLastVerifiedBy(authentication.getName());
        auditService.record(new AuditService.Entry(null, authentication.getName(), "EVIDENCE_FILE_VERIFIED",
                "Hash verification of file #" + fileId + ": " + status + (computed == null ? "" : " (computed " + computed + ")"),
                status == EvidenceSourceFile.IntegrityStatus.VERIFIED, file.getInvestigationCase().getId(), ENTITY, String.valueOf(fileId), null));
        return new VerificationResponse(fileId, status, file.getSha256(), computed, now, authentication.getName(), message);
    }

    @Transactional(readOnly = true)
    public EvidenceFileResponse view(Long fileId, Authentication authentication) {
        EvidenceSourceFile file = requireViewable(fileId, authentication);
        auditService.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_FILE_VIEWED",
                "Viewed original evidence file metadata").forCase(file.getInvestigationCase().getId()).entity(ENTITY, fileId));
        return toResponse(file);
    }

    @Transactional(readOnly = true)
    public void recordRejectedModification(Long fileId, Authentication authentication) {
        var file = requireViewable(fileId, authentication);
        auditService.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_MODIFICATION_REJECTED",
                "Rejected a request to modify the stored original")
                .forCase(file.getInvestigationCase().getId()).entity(ENTITY, fileId).failed());
    }

    @Transactional(readOnly = true)
    public void recordTransfer(Long fileId, String recipient, String reference, Authentication authentication) {
        var file = requireViewable(fileId, authentication);
        caseAccessService.requireEditable(file.getInvestigationCase().getId(), authentication);
        if (recipient.chars().anyMatch(Character::isISOControl) || reference.chars().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Transfer fields must be single-line text");
        }
        auditService.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_CUSTODY_TRANSFER",
                "Recorded handoff to " + recipient.strip() + " (reference: " + reference.strip() + ")")
                .forCase(file.getInvestigationCase().getId()).entity(ENTITY, fileId));
    }

    public record Download(Path path, String fileName, String contentType, long size) {}

    @Transactional(readOnly = true)
    public byte[] readArchivedPhoto(Long fileId, String name, Authentication authentication) {
        var file = requireViewable(fileId, authentication);
        if (file.getSourceFormat() == EvidenceSourceFile.SourceFormat.XML || name == null
                || !name.matches("(?i)[a-z0-9][a-z0-9._-]{0,120}\\.png")
                || !storageService.exists(file.getStorageKey())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No supported image is attached to this record");
        }
        try (var archive = new ZipFile(storageService.resolve(file.getStorageKey()).toFile())) {
            var entry = archive.getEntry("media/" + name);
            if (entry == null || entry.isDirectory() || entry.getSize() < PNG_SIGNATURE.length || entry.getSize() > MAX_PREVIEW_BYTES) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No supported image is attached to this record");
            }
            if (!Objects.equals(file.getSha256(), storageService.sha256(file.getStorageKey()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Original archive did not pass integrity verification");
            }
            try (var stream = archive.getInputStream(entry)) {
                byte[] bytes = stream.readNBytes(MAX_PREVIEW_BYTES + 1);
                if (bytes.length < PNG_SIGNATURE.length || bytes.length > MAX_PREVIEW_BYTES
                        || !Arrays.equals(bytes, 0, PNG_SIGNATURE.length, PNG_SIGNATURE, 0, PNG_SIGNATURE.length)) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The attached image could not be previewed");
                }
                return bytes;
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The original archive could not be read");
        }
    }

    @Transactional(readOnly = true)
    public Download download(Long fileId, Authentication authentication) {
        EvidenceSourceFile file = requireViewable(fileId, authentication);
        if (!storageService.exists(file.getStorageKey())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "The stored original file could not be found");
        }
        auditService.record(new AuditService.Entry(null, authentication.getName(), "EVIDENCE_FILE_DOWNLOADED",
                "Downloaded original evidence file #" + fileId + " (SHA-256 " + file.getSha256() + ")",
                true, file.getInvestigationCase().getId(), ENTITY, String.valueOf(fileId), null));
        String contentType = file.getSourceFormat() == EvidenceSourceFile.SourceFormat.XML ? "application/xml" : "application/zip";
        return new Download(storageService.resolve(file.getStorageKey()), file.getOriginalFileName(), contentType, file.getSizeBytes());
    }

    @Transactional(readOnly = true)
    public List<CustodyEvent> custody(Long fileId, Authentication authentication) {
        requireViewable(fileId, authentication);
        return auditLogRepository.findByEntityTypeAndEntityIdOrderByIdAsc(ENTITY, String.valueOf(fileId)).stream()
                .map(entry -> new CustodyEvent(entry.getId(), entry.getTimestamp(), entry.getUsername(), entry.getAction(), entry.getDescription(), entry.isSuccess()))
                .toList();
    }

    public EvidenceFileResponse toResponse(EvidenceSourceFile file) {
        var investigationCase = file.getInvestigationCase();
        var device = file.getDevice();
        return new EvidenceFileResponse(
                file.getId(),
                investigationCase.getId(),
                investigationCase.getCaseNumber(),
                device == null ? null : device.getId(),
                device == null ? null : device.getDeviceName(),
                file.getOriginalFileName(),
                file.getContentType(),
                file.getSourceFormat(),
                file.getSizeBytes(),
                file.getSha256(),
                file.getImportedBy(),
                file.getImportedAt(),
                file.getProcessingStatus(),
                file.getIntegrityStatus(),
                file.getLastVerifiedAt(),
                file.getLastVerifiedBy(),
                file.getRecordsExtracted(),
                file.getDuplicatesSkipped(),
                file.getTimestampIssues(),
                file.getId() == null ? null : jobService.latestForFile(file.getId())
        );
    }

    private EvidenceSourceFile requireViewable(Long fileId, Authentication authentication) {
        EvidenceSourceFile file = fileRepository.findWithCaseById(fileId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Evidence file not found"));
        caseAccessService.assertCanView(file.getInvestigationCase(), authentication);
        return file;
    }

    /**
     * Display name only: strips directories and control characters. Never used in storage paths.
     */
    static String sanitizeFileName(String original) {
        if (original == null || original.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The uploaded file has no name");
        }
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The uploaded file name is not valid");
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
