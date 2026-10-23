package com.ouisani.aios.sdk.v1;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * References to canonical authorization facts owned by the Neuron control
 * plane.  The SDK transports these references but never treats them as local
 * authorization; the operation boundary must resolve and verify every row.
 */
public record CanonicalGovernanceContext(
        StableId actionId,
        String actionDigest,
        StableId delegationId,
        StableId policyDecisionId,
        StableId approvalId
) {
    public static final SchemaVersion SCHEMA_VERSION = SchemaVersion.V1_0;

    public CanonicalGovernanceContext {
        actionId = Objects.requireNonNull(actionId, "canonical action id must not be null");
        actionDigest = SdkValidation.digest(actionDigest, "canonical action digest");
        delegationId = Objects.requireNonNull(delegationId,
                "canonical delegation id must not be null");
        policyDecisionId = Objects.requireNonNull(policyDecisionId,
                "canonical policy decision id must not be null");
        approvalId = Objects.requireNonNull(approvalId,
                "canonical approval id must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", SCHEMA_VERSION.wireValue());
        result.put("actionId", actionId.value());
        result.put("actionDigest", actionDigest);
        result.put("delegationId", delegationId.value());
        result.put("policyDecisionId", policyDecisionId.value());
        result.put("approvalId", approvalId.value());
        return Map.copyOf(result);
    }

    /** Stable digest of references only; no request payload or secret. */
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
}
