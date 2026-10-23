package com.ouisani.aios.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Small fail-closed subset of JSON Schema used at the MCP boundary.
 *
 * <p>The gateway intentionally supports only the structural keywords it can
 * validate deterministically.  A schema using an unsupported composition
 * keyword is rejected instead of being treated as unconstrained.</p>
 */
final class McpSchemaValidator {
    private McpSchemaValidator() {
    }

    static String validateSchema(JsonNode schema) {
        if (schema == null || !schema.isObject()) return "mcp_schema_not_object";
        String type = schema.path("type").asText("");
        if (!"object".equals(type)) return "mcp_schema_root_must_be_object";
        for (String unsupported : new String[]{"$ref", "oneOf", "anyOf", "allOf", "not", "if", "then", "else"}) {
            if (schema.has(unsupported)) return "mcp_schema_unsupported_keyword";
        }
        JsonNode properties = schema.get("properties");
        if (properties != null && !properties.isObject()) return "mcp_schema_properties_invalid";
        JsonNode required = schema.get("required");
        if (required != null && !required.isArray()) return "mcp_schema_required_invalid";
        if (required != null) {
            Set<String> names = new HashSet<>();
            for (JsonNode value : required) {
                if (!value.isTextual() || value.asText().isBlank()) return "mcp_schema_required_invalid";
                names.add(value.asText());
                if (properties == null || !properties.has(value.asText())) {
                    return "mcp_schema_required_property_missing";
                }
            }
        }
        if (schema.has("additionalProperties") && !schema.get("additionalProperties").isBoolean()) {
            return "mcp_schema_additional_properties_invalid";
        }
        if (properties != null) {
            Iterator<JsonNode> children = properties.elements();
            while (children.hasNext()) {
                String nestedFailure = validateNestedSchema(children.next());
                if (nestedFailure != null) return nestedFailure;
            }
        }
        return null;
    }

    static String validateArguments(JsonNode schema, JsonNode value) {
        String schemaFailure = validateSchema(schema);
        if (schemaFailure != null) return schemaFailure;
        return validateNode(schema, value);
    }

    private static String validateNestedSchema(JsonNode schema) {
        if (schema == null || !schema.isObject()) return "mcp_schema_nested_invalid";
        for (String unsupported : new String[]{"$ref", "oneOf", "anyOf", "allOf", "not", "if", "then", "else"}) {
            if (schema.has(unsupported)) return "mcp_schema_unsupported_keyword";
        }
        String type = schema.path("type").asText("");
        if (type.isBlank()) return "mcp_schema_nested_type_missing";
        if ("object".equals(type)) {
            return validateSchema(schema);
        }
        if ("array".equals(type) && schema.has("items")) {
            return validateNestedSchema(schema.get("items"));
        }
        return Set.of("string", "integer", "number", "boolean", "null", "array").contains(type)
                ? null : "mcp_schema_type_unsupported";
    }

    private static String validateNode(JsonNode schema, JsonNode value) {
        String type = schema.path("type").asText("");
        if (!matchesType(type, value)) return "mcp_arguments_type_mismatch";
        JsonNode enumeration = schema.get("enum");
        if (enumeration != null && enumeration.isArray()) {
            boolean found = false;
            for (JsonNode allowed : enumeration) if (allowed.equals(value)) found = true;
            if (!found) return "mcp_arguments_enum_mismatch";
        }
        if (value != null && value.isObject()) {
            JsonNode required = schema.get("required");
            if (required != null) for (JsonNode name : required) {
                if (!value.has(name.asText())) return "mcp_arguments_required_missing";
            }
            JsonNode properties = schema.get("properties");
            boolean allowAdditional = !schema.has("additionalProperties")
                    || schema.path("additionalProperties").asBoolean(true);
            Iterator<String> names = value.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (properties == null || !properties.has(name)) {
                    if (!allowAdditional) return "mcp_arguments_unknown_property";
                    continue;
                }
                String failure = validateNode(properties.get(name), value.get(name));
                if (failure != null) return failure;
            }
        } else if (value != null && value.isArray() && schema.has("items")) {
            for (JsonNode item : value) {
                String failure = validateNode(schema.get("items"), item);
                if (failure != null) return failure;
            }
        }
        return null;
    }

    private static boolean matchesType(String type, JsonNode value) {
        if (value == null) return false;
        return switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> false;
        };
    }
}
