package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.controlplane.domain.resource.SecretRef;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Immutable snapshot of one trusted MCP tools/list response. */
public record McpCapabilityManifest(
        String schemaVersion,
        String serverIdentity,
        String protocolVersion,
        String manifestDigest,
        List<McpCapabilityDescriptor> capabilities,
        SecretRef credentialRef,
        Instant discoveredAt) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public McpCapabilityManifest {
        if (!CURRENT_SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalArgumentException("unsupported MCP manifest schema version");
        }
        serverIdentity = require(serverIdentity, "serverIdentity");
        protocolVersion = require(protocolVersion, "protocolVersion");
        List<McpCapabilityDescriptor> copy = new ArrayList<>(
                Objects.requireNonNull(capabilities, "capabilities must not be null"));
        copy.sort(Comparator.comparing(McpCapabilityDescriptor::toolName));
        for (int i = 1; i < copy.size(); i++) {
            if (copy.get(i - 1).toolName().equals(copy.get(i).toolName())) {
                throw new IllegalArgumentException("duplicate MCP tool in manifest");
            }
        }
        for (McpCapabilityDescriptor descriptor : copy) {
            if (!serverIdentity.equals(descriptor.serverIdentity())
                    || !protocolVersion.equals(descriptor.protocolVersion())) {
                throw new IllegalArgumentException("MCP capability identity mismatch");
            }
        }
        capabilities = List.copyOf(copy);
        String expected = computeDigest(serverIdentity, protocolVersion, capabilities);
        manifestDigest = require(manifestDigest, "manifestDigest");
        if (!manifestDigest.equals(expected)) throw new IllegalArgumentException("MCP manifest digest mismatch");
        discoveredAt = Objects.requireNonNull(discoveredAt, "discoveredAt must not be null");
    }

    public Optional<McpCapabilityDescriptor> find(String toolName) {
        return capabilities.stream().filter(value -> value.toolName().equals(toolName)).findFirst();
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", schemaVersion);
        result.put("serverIdentity", serverIdentity);
        result.put("protocolVersion", protocolVersion);
        result.put("manifestDigest", manifestDigest);
        result.put("capabilities", capabilities.stream().map(McpCapabilityDescriptor::toWire).toList());
        if (credentialRef != null) result.put("credentialRef", credentialRef.key());
        result.put("discoveredAt", discoveredAt.toString());
        return Map.copyOf(result);
    }

    static String computeDigest(String serverIdentity, String protocolVersion,
                                List<McpCapabilityDescriptor> capabilities) {
        StringBuilder value = new StringBuilder();
        value.append(serverIdentity).append('|').append(protocolVersion);
        capabilities.stream().sorted(Comparator.comparing(McpCapabilityDescriptor::toolName))
                .forEach(descriptor -> value.append('|').append(descriptor.toolName())
                        .append('|').append(descriptor.schemaDigest())
                        .append('|').append(descriptor.readOnly())
                        .append('|').append(descriptor.governanceBoundary().name()));
        return McpJsonCanonicalizer.sha256(value.toString());
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }
}
