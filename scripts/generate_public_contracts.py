#!/usr/bin/env python3
"""Generate the checked-in REST v1 OpenAPI document from its route inventory.

The generator uses only the Python standard library and stable insertion data.
Run it from the repository root; generated files must not be edited manually.
"""

from __future__ import annotations

import json
from pathlib import Path
import re
import shutil


ROOT = Path(__file__).resolve().parents[1]
ROUTES_FILE = ROOT / "docs" / "contracts" / "rest-v1.routes.json"
OUTPUT_FILE = ROOT / "neuron-java" / "src" / "main" / "resources" / "contracts" / "rest" / "v1" / "openapi.json"
ADAPTER_GOLDEN_DIR = ROOT / "neuron-java" / "src" / "main" / "resources" / "contracts" / "agent-adapter" / "v1" / "golden"
CROSS_LANGUAGE_DIRS = [
    ROOT / "docs" / "contracts" / "fixtures" / "typescript" / "agent-adapter-v1",
    ROOT / "docs" / "contracts" / "fixtures" / "python" / "agent-adapter-v1",
]


def ref(name: str) -> dict[str, str]:
    return {"$ref": f"#/components/schemas/{name}"}


def parameter(name: str, location: str, required: bool = True) -> dict:
    return {
        "name": name,
        "in": location,
        "required": required,
        "schema": {"type": "string", "minLength": 1, "maxLength": 512},
    }


def operation(route: dict) -> dict:
    method = route["method"].lower()
    path = route["path"]
    operation_id = method + "_" + re.sub(r"[^A-Za-z0-9]+", "_", path).strip("_")
    parameters = [parameter(name[1:-1], "path") for name in re.findall(r"\{[^}]+\}", path)]
    if route["cursor"]:
        parameters.append({
            "name": "cursor",
            "in": "query",
            "required": False,
            "description": "Opaque event or list cursor; do not interpret as a page number.",
            "schema": {"$ref": "#/components/schemas/Cursor"},
        })
    if route["command"]:
        parameters.append({
            "name": "Idempotency-Key",
            "in": "header",
            "required": True,
            "description": "Stable command key. Same key and digest returns the original result; a different digest is a conflict.",
            "schema": {"type": "string", "pattern": "^[A-Za-z0-9][A-Za-z0-9._:/-]*$", "maxLength": 256},
        })
    result_schema = ref("Page") if route["cursor"] else (ref("CommandResponse") if route["command"] else ref("ResourceResponse"))
    response_code = "202" if route["command"] else "200"
    result = {
        "operationId": operation_id,
        "tags": [route["tag"]],
        "security": [{"bearerAuth": []}],
        "parameters": parameters,
        "responses": {
            response_code: {"description": "Successful response", "content": {"application/json": {"schema": result_schema}}},
            "400": {"description": "Invalid request", "content": {"application/json": {"schema": ref("ErrorResponse")}}},
            "401": {"description": "Session is missing or expired", "content": {"application/json": {"schema": ref("ErrorResponse")}}},
            "403": {"description": "The authenticated principal is not allowed in this scope", "content": {"application/json": {"schema": ref("ErrorResponse")}}},
            "409": {"description": "Idempotency or version conflict", "content": {"application/json": {"schema": ref("ErrorResponse")}}},
        },
    }
    if route.get("legacyPath"):
        result["x-legacyPath"] = route["legacyPath"]
    if route["command"]:
        result["requestBody"] = {
            "required": True,
            "content": {"application/json": {"schema": ref("CommandRequest")}},
        }
    return result


def schemas() -> dict:
    string_id = {"type": "string", "pattern": "^[A-Za-z0-9][A-Za-z0-9._:/-]*$", "maxLength": 128}
    return {
        "Cursor": {"type": "string", "minLength": 1, "maxLength": 512},
        "CommandRequest": {
            "type": "object",
            "description": "Route-specific stable command DTO. Unknown optional fields are ignored by a v1 reader.",
            "additionalProperties": True,
        },
        "CommandResponse": {
            "type": "object",
            "required": ["outcome", "traceId"],
            "properties": {
                "outcome": {"type": "string", "minLength": 1, "maxLength": 64},
                "requestId": string_id,
                "idempotencyKey": string_id,
                "traceId": string_id,
                "data": {"type": "object", "additionalProperties": True},
            },
            "additionalProperties": True,
        },
        "ResourceResponse": {
            "type": "object",
            "required": ["data", "traceId"],
            "properties": {
                "data": {"type": "object", "additionalProperties": True},
                "traceId": string_id,
            },
            "additionalProperties": True,
        },
        "Page": {
            "type": "object",
            "required": ["items", "hasMore", "traceId"],
            "properties": {
                "items": {"type": "array", "items": {"type": "object", "additionalProperties": True}},
                "nextCursor": {"type": ["string", "null"], "maxLength": 512},
                "hasMore": {"type": "boolean"},
                "traceId": string_id,
            },
            "additionalProperties": True,
        },
        "Error": {
            "type": "object",
            "required": ["code", "message", "retryable", "traceId"],
            "properties": {
                "code": {"type": "string", "pattern": "^[A-Z][A-Z0-9_:-]{1,79}$"},
                "message": {"type": "string", "minLength": 1, "maxLength": 2000},
                "retryable": {"type": "boolean"},
                "traceId": string_id,
                "details": {"type": "object", "additionalProperties": {"type": "string", "maxLength": 512}},
            },
            "additionalProperties": True,
        },
        "ErrorResponse": {"type": "object", "required": ["error"], "properties": {"error": ref("Error")}, "additionalProperties": False},
        "Event": {
            "type": "object",
            "required": ["schemaVersion", "eventId", "type", "sequence", "timestamp", "traceId", "payload"],
            "properties": {
                "schemaVersion": {"const": "1.0"},
                "eventId": string_id,
                "type": {"type": "string", "minLength": 1, "maxLength": 128},
                "sequence": {"type": "integer", "minimum": 0},
                "timestamp": {"type": "string", "format": "date-time"},
                "traceId": string_id,
                "organizationId": string_id,
                "executorId": string_id,
                "agentProfileId": string_id,
                "agentInstanceId": string_id,
                "resourceSpaceId": string_id,
                "missionId": string_id,
                "runId": string_id,
                "nodeId": string_id,
                "policySetId": string_id,
                "payload": {"type": "object", "required": ["kind", "fields"], "additionalProperties": True},
            },
            "additionalProperties": True,
        },
        "Executor": {"type": "object", "required": ["executorId", "adapterType", "protocolVersion", "status", "governanceLevel"], "properties": {"executorId": string_id, "adapterType": {"type": "string"}, "protocolVersion": {"type": "string"}, "status": {"type": "string"}, "governanceLevel": {"type": "string"}}, "additionalProperties": True},
        "Organization": {"type": "object", "required": ["organizationId", "displayName", "status"], "properties": {"organizationId": string_id, "displayName": {"type": "string"}, "status": {"type": "string"}}, "additionalProperties": True},
        "Mission": {"type": "object", "required": ["missionId", "organizationId", "resourceSpaceId", "policySetId", "goal", "status"], "properties": {"missionId": string_id, "organizationId": string_id, "resourceSpaceId": string_id, "policySetId": string_id, "goal": {"type": "string"}, "status": {"type": "string"}}, "additionalProperties": True},
        "Run": {"type": "object", "required": ["runId", "organizationId", "missionId", "status"], "properties": {"runId": string_id, "organizationId": string_id, "missionId": string_id, "status": {"type": "string"}}, "additionalProperties": True},
        "Approval": {"type": "object", "required": ["approvalId", "organizationId", "runId", "status", "actionDigest"], "properties": {"approvalId": string_id, "organizationId": string_id, "runId": string_id, "status": {"type": "string"}, "actionDigest": {"type": "string"}}, "additionalProperties": True},
        "Artifact": {"type": "object", "required": ["artifactId", "organizationId", "runId", "mediaType", "contentDigest"], "properties": {"artifactId": string_id, "organizationId": string_id, "runId": string_id, "mediaType": {"type": "string"}, "contentDigest": {"type": "string"}}, "additionalProperties": True},
    }


def build() -> dict:
    routes = json.loads(ROUTES_FILE.read_text(encoding="utf-8"))
    paths: dict[str, dict] = {}
    for route in routes:
        paths.setdefault(route["path"], {})[route["method"].lower()] = operation(route)
    return {
        "openapi": "3.1.0",
        "jsonSchemaDialect": "https://json-schema.org/draft/2020-12/schema",
        "info": {
            "title": "Neuron Control Plane REST API",
            "version": "1.0.0",
            "description": "Stable /api/v1 contract. Routes authenticate, validate and map DTOs; they do not expose domain or persistence objects.",
        },
        "servers": [{"url": "/"}],
        "security": [{"bearerAuth": []}],
        "tags": [{"name": tag} for tag in sorted({route["tag"] for route in routes})],
        "paths": paths,
        "components": {
            "securitySchemes": {"bearerAuth": {"type": "http", "scheme": "bearer", "bearerFormat": "NeuronSession"}},
            "schemas": schemas(),
        },
        "x-contractVersion": "1.0",
        "x-compatibility": {
            "unknownFields": "ignore",
            "removedOrRenamedField": "requires-v2",
            "idempotency": "same-key-and-digest-returns-original-result; different-digest-is-conflict",
            "cursor": "opaque; resume from the returned cursor and deduplicate by eventId",
            "errors": "ApiErrorResponse with code/message/retryable/traceId/details",
        },
        "x-generatedFrom": "docs/contracts/rest-v1.routes.json",
    }


def main() -> None:
    OUTPUT_FILE.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT_FILE.write_text(json.dumps(build(), ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(f"generated {OUTPUT_FILE.relative_to(ROOT)}")
    for destination in CROSS_LANGUAGE_DIRS:
        destination.mkdir(parents=True, exist_ok=True)
        for source in sorted(ADAPTER_GOLDEN_DIR.glob("*.json")):
            shutil.copyfile(source, destination / source.name)
        print(f"copied adapter fixtures to {destination.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
