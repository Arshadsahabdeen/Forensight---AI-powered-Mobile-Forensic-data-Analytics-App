package com.forensics.platform.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceCertificateServiceTest {
    @Test
    void trustedPublicKeyVerifiesOriginalPayloadAndRejectsChanges() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var base64 = Base64.getEncoder();
        byte[] payload = "synthetic integrity statement".getBytes(StandardCharsets.UTF_8);
        var certificate = EvidenceCertificateService.sign(payload,
                base64.encodeToString(keys.getPrivate().getEncoded()),
                base64.encodeToString(keys.getPublic().getEncoded()));
        byte[] signature = Base64.getDecoder().decode(certificate.signatureBase64());

        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(keys.getPublic());
        verifier.update(Base64.getDecoder().decode(certificate.payloadBase64()));
        assertThat(verifier.verify(signature)).isTrue();

        verifier.update("changed statement".getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.verify(signature)).isFalse();
    }
}
