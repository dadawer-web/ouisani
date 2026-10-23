package com.ouisani.aios.core.controlplane.domain.operation;

import com.ouisani.aios.core.controlplane.domain.common.StableId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * The canonical authorization facts that a v1 adapter operation may carry.
 *
 * <p>These are references, not caller-provided authorization claims.  The
 * operation repository must resolve every reference in the same SQLite
 * transaction before it can mark an operation as verified.</p>
 */
public record CanonicalGovernanceContext(
        StableId actionId,
        String actionDigest,
        StableId delegationId,
        StableId policyDecisionId,
        StableId approvalId
) {

    public static final String SCHEMA_VERSION = "1.0";

    public CanonicalGovernanceContext {
        actionId = Objects.requireNonNull(actionId, "canonical action id must not be null");
        actionDigest = requireText(actionDigest, "canonical action digest", 256);
        delegationId = Objects.requireNonNull(delegationId,
                "canonical delegation id must not be null");
        policyDecisionId = Objects.requireNonNull(policyDecisionId,
                "canonical policy decision id must not be null");
        approvalId = Objects.requireNonNull(approvalId,
                "canonical approval id must not be null");
    }

    /** Stable digest of references only; no request parameters or secrets. */
    public String digest() {
        String value = actionId.value() + "|" + actionDigest + "|" + delegationId.value()
                + "|" + policyDecisionId.value() + "|" + approvalId.value();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String requireText(String value, String field, int maxLength) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim()) || result.length() > maxLength) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        if (field.endsWith("action digest")
                && !result.matches("sha256:[0-9a-fA-F]{16,128}")) {
            throw new IllegalArgumentException(field + " must be a SHA-256 reference");
        }
        return result;
    }
}
