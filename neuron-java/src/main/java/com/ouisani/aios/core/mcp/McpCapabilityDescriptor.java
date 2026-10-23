package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.executor.GovernanceLevel;
import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Versioned, server-bound MCP capability descriptor. */
public record McpCapabilityDescriptor(
        String schemaVersion,
        StableId capabilityId,
        String serverIdentity,
        String serverName,
        String protocolVersion,
        String toolName,
        String description,
        String inputSchema,
        String schemaDigest,
        boolean readOnly,
        McpGovernanceBoundary governanceBoundary,
        GovernanceLevel verifiedGovernance,
        SecretRef credentialRef,
        Instant discoveredAt) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public McpCapabilityDescriptor {
        schemaVersion = require(schemaVersion, "schemaVersion");
        if (!CURRENT_SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalArgumentException("unsupported MCP capability schema version");
        }
        capabilityId = Objects.requireNonNull(capabilityId, "capability id must not be null");
        serverIdentity = require(serverIdentity, "serverIdentity");
        serverName = require(serverName, "serverName");
        protocolVersion = require(protocolVersion, "protocolVersion");
        toolName = require(toolName, "toolName");
        description = com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer
                .redact(description == null ? "" : description.trim());
        inputSchema = McpJsonCanonicalizer.canonicalize(inputSchema, "inputSchema");
        if (McpJsonCanonicalizer.containsSensitiveText(McpJsonCanonicalizer.parse(inputSchema, "inputSchema"))) {
            throw new IllegalArgumentException("MCP schema contains sensitive text");
        }
        String failure = McpSchemaValidator.validateSchema(
                McpJsonCanonicalizer.parse(inputSchema, "inputSchema"));
        if (failure != null) throw new IllegalArgumentException(failure);
        schemaDigest = require(schemaDigest, "schemaDigest");
        if (!schemaDigest.equals(McpJsonCanonicalizer.sha256(inputSchema))) {
            throw new IllegalArgumentException("MCP schema digest mismatch");
        }
        governanceBoundary = Objects.requireNonNull(governanceBoundary,
                "MCP governance boundary must not be null");
        verifiedGovernance = Objects.requireNonNull(verifiedGovernance,
                "MCP verified governance must not be null");
        if (governanceBoundary == McpGovernanceBoundary.SERVER_SIDE_EFFECTS_UNINTERCEPTED
                && verifiedGovernance.atLeast(GovernanceLevel.GOVERNED)) {
            throw new IllegalArgumentException("unintercepted MCP effects cannot be GOVERNED");
        }
        if (!readOnly && verifiedGovernance == GovernanceLevel.GOVERNED) {
            throw new IllegalArgumentException("unverified MCP write cannot be GOVERNED");
        }
        discoveredAt = Objects.requireNonNull(discoveredAt, "discoveredAt must not be null");
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", schemaVersion);
        result.put("capabilityId", capabilityId.value());
        result.put("serverIdentity", serverIdentity);
        result.put("serverName", serverName);
        result.put("protocolVersion", protocolVersion);
        result.put("toolName", toolName);
        result.put("description", com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer.redact(description));
        result.put("inputSchema", inputSchema);
        result.put("schemaDigest", schemaDigest);
        result.put("readOnly", readOnly);
        result.put("governanceBoundary", governanceBoundary.name());
        result.put("verifiedGovernance", verifiedGovernance.name());
        if (credentialRef != null) result.put("credentialRef", credentialRef.key());
        result.put("discoveredAt", discoveredAt.toString());
        return Map.copyOf(result);
    }

    private static String require(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }
}
