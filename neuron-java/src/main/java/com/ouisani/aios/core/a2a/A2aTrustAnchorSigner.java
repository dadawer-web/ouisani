package com.ouisani.aios.core.a2a;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;

/** HMAC proof for an operator-approved remote-node SecretRef trust anchor. */
final class A2aTrustAnchorSigner {

    private static final String ALGORITHM = "HmacSHA256";
    private static final String PREFIX = "A2A-HMAC-SHA256 ";

    private A2aTrustAnchorSigner() {
    }

    static String sign(A2aMessage message, String secret) {
        byte[] key = key(secret);
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return PREFIX + Base64.getEncoder().encodeToString(
                    mac.doFinal(message.signingMaterial().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("A2A_SIGNATURE_UNAVAILABLE", failure);
        }
    }

    static boolean verify(A2aMessage message, String signature, String secret) {
        if (signature == null || signature.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        try {
            String expected = sign(message, secret);
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    signature.trim().getBytes(StandardCharsets.US_ASCII));
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static byte[] key(String secret) {
        String value = Objects.requireNonNull(secret, "A2A trust anchor secret must not be null");
        if (value.isBlank() || value.length() > 4096) {
            throw new IllegalArgumentException("A2A_TRUST_ANCHOR_UNAVAILABLE");
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
