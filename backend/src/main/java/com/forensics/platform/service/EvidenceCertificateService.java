package com.forensics.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forensics.platform.dto.IngestionDtos.VerificationResponse;
import com.forensics.platform.repository.AuditLogRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

@Service
public class EvidenceCertificateService {
    private static final String ALGORITHM = "Ed25519";
    private final EvidenceFileService files;
    private final AuditLogRepository auditLogs;
    private final AuditService audit;
    private final ObjectMapper json;
    private final String privateKey;
    private final String publicKey;

    public EvidenceCertificateService(EvidenceFileService files, AuditLogRepository auditLogs, AuditService audit,
                                      ObjectMapper json,
                                      @Value("${EVIDENCE_SIGNING_PRIVATE_KEY:}") String privateKey,
                                      @Value("${EVIDENCE_SIGNING_PUBLIC_KEY:}") String publicKey) {
        this.files = files;
        this.auditLogs = auditLogs;
        this.audit = audit;
        this.json = json;
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    public record Payload(int version, long caseId, String originalFileName, long sizeBytes,
                          VerificationResponse verification, long auditEntryId, String auditEntryHash) {}

    public record Certificate(String algorithm, String keySha256, String payloadBase64, String signatureBase64) {}

    public Certificate issue(Long fileId, Authentication authentication) {
        var file = files.get(fileId, authentication);
        if (privateKey.isBlank() || publicKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Evidence certificate signing is not configured");
        }
        var verification = files.verify(fileId, authentication);
        var checkpoint = auditLogs.findTopByEntryHashIsNotNullOrderByIdDesc()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Audit checkpoint is unavailable"));
        var payload = new Payload(1, file.caseId(), file.originalFileName(), file.sizeBytes(),
                verification, checkpoint.getId(), checkpoint.getEntryHash());
        Certificate certificate;
        try {
            certificate = sign(json.writeValueAsBytes(payload), privateKey, publicKey);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Evidence certificate signing failed");
        }
        audit.record(AuditService.Entry.of(authentication.getName(), "EVIDENCE_CERTIFICATE_ISSUED",
                "Issued signed integrity certificate for verification status " + verification.status())
                .forCase(file.caseId()).entity("EVIDENCE_FILE", fileId));
        return certificate;
    }

    static Certificate sign(byte[] payload, String privateKey, String publicKey) throws GeneralSecurityException {
        var decoder = Base64.getDecoder();
        var encoder = Base64.getEncoder();
        var factory = KeyFactory.getInstance(ALGORITHM);
        byte[] publicDer = decoder.decode(publicKey);
        var signer = Signature.getInstance(ALGORITHM);
        signer.initSign(factory.generatePrivate(new PKCS8EncodedKeySpec(decoder.decode(privateKey))));
        signer.update(payload);
        byte[] signature = signer.sign();

        var verifier = Signature.getInstance(ALGORITHM);
        verifier.initVerify(factory.generatePublic(new X509EncodedKeySpec(publicDer)));
        verifier.update(payload);
        if (!verifier.verify(signature)) {
            throw new GeneralSecurityException("Signing key pair does not match");
        }
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(publicDer));
        return new Certificate(ALGORITHM, fingerprint, encoder.encodeToString(payload), encoder.encodeToString(signature));
    }
}
