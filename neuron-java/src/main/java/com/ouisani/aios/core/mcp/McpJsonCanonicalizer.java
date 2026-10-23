package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/** Deterministic JSON normalisation used for MCP schema and action digests. */
final class McpJsonCanonicalizer {
    static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private McpJsonCanonicalizer() {
    }

    static JsonNode parse(String json, String field) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException(field + " is missing");
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null) throw new IllegalArgumentException(field + " is empty");
            return node;
        } catch (Exception failure) {
            throw new IllegalArgumentException(field + " is invalid JSON", failure);
        }
    }

    static String canonicalize(String json, String field) {
        return canonicalize(parse(json, field));
    }

    static String canonicalize(JsonNode node) {
        Objects.requireNonNull(node, "JSON node must not be null");
        return canonical(node).toString();
    }

    static String sha256(String canonicalJson) {
        Objects.requireNonNull(canonicalJson, "canonical JSON must not be null");
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    static boolean containsSensitiveText(JsonNode node) {
        if (node == null) return false;
        if (node.isTextual()) {
            return !com.ouisani.aios.core.controlplane.domain.evidence.EvidenceSanitizer
                    .redact(node.asText()).equals(node.asText());
        }
        if (node.isObject()) {
            Iterator<JsonNode> values = node.elements();
            while (values.hasNext()) if (containsSensitiveText(values.next())) return true;
        } else if (node.isArray()) {
            for (JsonNode value : node) if (containsSensitiveText(value)) return true;
        }
        return false;
    }

    private static JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            ArrayList<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            Collections.sort(names);
            for (String name : names) result.set(name, canonical(node.get(name)));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JsonNodeFactory.instance.arrayNode();
            for (JsonNode value : node) result.add(canonical(value));
            return result;
        }
        return node;
    }
}
