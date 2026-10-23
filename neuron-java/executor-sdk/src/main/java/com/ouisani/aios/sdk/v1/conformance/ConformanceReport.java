package com.ouisani.aios.sdk.v1.conformance;

import com.ouisani.aios.sdk.v1.ExecutorDescriptor;
import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StableId;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable machine-readable certification output for one adapter implementation. */
public final class ConformanceReport {
    private final String implementationId;
    private final String protocolVersion;
    private final Instant runAt;
    private final Instant expiresAt;
    private final ConformanceLevel declaredLevel;
    private final ConformanceLevel certifiedLevel;
    private final List<CaseResult> cases;

    public ConformanceReport(String implementationId, SchemaVersion protocolVersion,
                             Instant runAt, Instant expiresAt,
                             ConformanceLevel declaredLevel,
                             ConformanceLevel certifiedLevel,
                             List<CaseResult> cases) {
        this.implementationId = requireText(implementationId, "implementation id");
        this.protocolVersion = Objects.requireNonNull(protocolVersion, "protocol version").wireValue();
        this.runAt = Objects.requireNonNull(runAt, "run time");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiry time");
        if (!expiresAt.isAfter(runAt)) throw new IllegalArgumentException("certification must expire after run");
        this.declaredLevel = Objects.requireNonNull(declaredLevel, "declared level");
        this.certifiedLevel = Objects.requireNonNull(certifiedLevel, "certified level");
        List<CaseResult> copy = new ArrayList<>(Objects.requireNonNull(cases, "cases"));
        copy.sort(Comparator.comparing(result -> result.testCase().ordinal()));
        this.cases = List.copyOf(copy);
    }

    public String implementationId() { return implementationId; }
    public String protocolVersion() { return protocolVersion; }
    public Instant runAt() { return runAt; }
    public Instant expiresAt() { return expiresAt; }
    public ConformanceLevel declaredLevel() { return declaredLevel; }
    public ConformanceLevel certifiedLevel() { return certifiedLevel; }
    public List<CaseResult> cases() { return cases; }

    /** Only an unexpired result for the same protocol can be displayed. */
    public ConformanceLevel displayLevel(Instant now, SchemaVersion currentProtocol) {
        Objects.requireNonNull(now, "display time");
        Objects.requireNonNull(currentProtocol, "current protocol");
        if (!expiresAt.isAfter(now) || !protocolVersion.equals(currentProtocol.wireValue())) {
            return ConformanceLevel.NONE;
        }
        return certifiedLevel;
    }

    public boolean passed(ConformanceCase testCase) {
        return cases.stream().filter(result -> result.testCase() == testCase)
                .findFirst().map(CaseResult::passed).orElse(false);
    }

    /** Stable JSON with sorted cases and no implementation object/class names. */
    public String toJson() {
        StringBuilder json = new StringBuilder("{");
        field(json, "implementationId", implementationId).append(',');
        field(json, "protocolVersion", protocolVersion).append(',');
        field(json, "runAt", runAt.toString()).append(',');
        field(json, "expiresAt", expiresAt.toString()).append(',');
        field(json, "declaredLevel", declaredLevel.name()).append(',');
        field(json, "certifiedLevel", certifiedLevel.name()).append(',');
        json.append("\"cases\":[");
        for (int i = 0; i < cases.size(); i++) {
            if (i > 0) json.append(',');
            json.append(cases.get(i).toJson());
        }
        json.append("]}");
        return json.toString();
    }

    public String toHumanSummary() {
        long passed = cases.stream().filter(CaseResult::passed).count();
        return "implementation=" + implementationId
                + " protocol=" + protocolVersion
                + " certified=" + certifiedLevel
                + " declared=" + declaredLevel
                + " cases=" + passed + "/" + cases.size()
                + " expiresAt=" + expiresAt;
    }

    public record CaseResult(ConformanceCase testCase, boolean passed, String detail,
                             List<StableId> evidenceRefs) {
        public CaseResult {
            testCase = Objects.requireNonNull(testCase, "test case");
            detail = requireText(detail, "case detail");
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        }

        private String toJson() {
            StringBuilder json = new StringBuilder("{");
            field(json, "case", testCase.name()).append(',');
            json.append("\"level\":\"").append(testCase.level().name()).append("\",");
            json.append("\"passed\":").append(passed).append(',');
            field(json, "detail", detail).append(',');
            json.append("\"evidenceRefs\":[");
            for (int i = 0; i < evidenceRefs.size(); i++) {
                if (i > 0) json.append(',');
                json.append('"').append(escape(evidenceRefs.get(i).value())).append('"');
            }
            return json.append("]}").toString();
        }
    }

    private static StringBuilder field(StringBuilder json, String name, String value) {
        return json.append('"').append(escape(name)).append("\":\"")
                .append(escape(value)).append('"');
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static String requireText(String value, String name) {
        String result = Objects.requireNonNull(value, name);
        if (result.isBlank() || !result.equals(result.trim())) throw new IllegalArgumentException(name + " is invalid");
        return result;
    }
}
