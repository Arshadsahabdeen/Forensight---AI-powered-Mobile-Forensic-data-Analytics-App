package com.forensics.platform.controller;

import com.forensics.platform.dto.IngestionDtos.CustodyEvent;
import com.forensics.platform.dto.IngestionDtos.EvidenceFileResponse;
import com.forensics.platform.dto.IngestionDtos.UploadResponse;
import com.forensics.platform.dto.IngestionDtos.VerificationResponse;
import com.forensics.platform.service.EvidenceFileService;
import com.forensics.platform.service.EvidenceCertificateService;
import com.forensics.platform.service.ProcessingJobRunner;
import com.forensics.platform.service.ProcessingJobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
public class EvidenceFileController {

    private final EvidenceFileService fileService;
    private final com.forensics.platform.service.BatchDeviceLinks batchLinks;
    private final ProcessingJobRunner jobRunner;
    private final EvidenceCertificateService certificateService;
    private final ProcessingJobService jobService;

    public EvidenceFileController(EvidenceFileService fileService, ProcessingJobRunner jobRunner, ProcessingJobService jobService, EvidenceCertificateService certificateService,
                                  com.forensics.platform.service.BatchDeviceLinks batchLinks) {
        this.fileService = fileService;
        this.batchLinks = batchLinks;
        this.certificateService = certificateService;
        this.jobRunner = jobRunner;
        this.jobService = jobService;
    }

    @Operation(summary = "Upload an original evidence file (.xml, .ufdr, .zip) to a case and queue it for processing")
    @PostMapping(value = "/cases/{caseId}/evidence-files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR')")
    public ResponseEntity<UploadResponse> upload(@PathVariable Long caseId,
                                                 @RequestParam(required = false) Long deviceId,
                                                 @RequestParam(defaultValue = "false") boolean reuseExisting,
                                                 @RequestPart("file") MultipartFile file,
                                                 Authentication authentication) {
        return accepted(fileService.receive(caseId, deviceId, file, reuseExisting, authentication), authentication);
    }

    /**
     * Submits the job only after {@link EvidenceFileService#receive} has committed, then returns
     * the current state (already final when processing runs synchronously).
     */
    ResponseEntity<UploadResponse> accepted(UploadResponse received, Authentication authentication) {
        if (received.job() == null) {
            return ResponseEntity.ok(new UploadResponse(received.file(), received.file().latestJob(), received.message()));
        }
        jobRunner.submit(received.job().id());
        EvidenceFileResponse file = fileService.get(received.file().id(), authentication);
        var job = jobService.detail(received.job().id(), authentication).job();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new UploadResponse(file, job, received.message()));
    }

    @Operation(summary = "Enrich previously imported records from the preserved original")
    @PostMapping("/evidence-files/{fileId}/reprocess")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR')")
    public ResponseEntity<UploadResponse> reprocess(@PathVariable Long fileId, Authentication authentication) {
        return accepted(fileService.reprocess(fileId, authentication), authentication);
    }

    @GetMapping("/cases/{caseId}/evidence-files/links")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public com.forensics.platform.service.BatchDeviceLinks.Result links(@PathVariable Long caseId,
                                                                     @RequestParam List<Long> fileIds,
                                                                     Authentication authentication) {
        return batchLinks.compare(caseId, fileIds, authentication);
    }

    @GetMapping("/cases/{caseId}/evidence-files")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public List<EvidenceFileResponse> list(@PathVariable Long caseId, Authentication authentication) {
        return fileService.listForCase(caseId, authentication);
    }

    @GetMapping("/evidence-files/{fileId}")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public EvidenceFileResponse get(@PathVariable Long fileId, Authentication authentication) {
        return fileService.view(fileId, authentication);
    }

    @RequestMapping(value = "/evidence-files/{fileId}", method = {RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE})
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public ResponseEntity<Void> rejectModification(@PathVariable Long fileId, Authentication authentication) {
        fileService.recordRejectedModification(fileId, authentication);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).allow(org.springframework.http.HttpMethod.GET).build();
    }

    @Operation(summary = "Recompute the stored file's SHA-256 and compare it with the hash recorded at import")
    @PostMapping("/evidence-files/{fileId}/verify")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public VerificationResponse verify(@PathVariable Long fileId, Authentication authentication) {
        return fileService.verify(fileId, authentication);
    }

    @PostMapping("/evidence-files/{fileId}/certificate")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public ResponseEntity<EvidenceCertificateService.Certificate> certificate(@PathVariable Long fileId,
                                                                              Authentication authentication) {
        var certificate = certificateService.issue(fileId, authentication);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=evidence-" + fileId + "-integrity.json")
                .body(certificate);
    }

    public record TransferRequest(@NotBlank @Size(max = 120) String recipient,
                                  @NotBlank @Size(max = 180) String reference) {}

    @PostMapping("/evidence-files/{fileId}/custody/transfers")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void transfer(@PathVariable Long fileId, @Valid @RequestBody TransferRequest request, Authentication authentication) {
        fileService.recordTransfer(fileId, request.recipient(), request.reference(), authentication);
    }

    @GetMapping("/evidence-files/{fileId}/custody")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public List<CustodyEvent> custody(@PathVariable Long fileId, Authentication authentication) {
        return fileService.custody(fileId, authentication);
    }

    @Operation(summary = "Download the preserved original evidence file (audited)")
    @GetMapping("/evidence-files/{fileId}/download")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public ResponseEntity<Resource> download(@PathVariable Long fileId, Authentication authentication) {
        EvidenceFileService.Download download = fileService.download(fileId, authentication);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(download.fileName(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(download.contentType()))
                .contentLength(download.size())
                .body(new FileSystemResource(download.path()));
    }
}
