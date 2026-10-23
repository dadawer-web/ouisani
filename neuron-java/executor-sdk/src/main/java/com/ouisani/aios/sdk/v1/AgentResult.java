package com.ouisani.aios.sdk.v1;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable result envelope containing references rather than large or secret content. */
public record AgentResult(
        StableId organizationId,
        StableId executorId,
        StableId runId,
        RunState status,
        String summary,
        List<ArtifactRef> artifacts,
        List<EvidenceRef> evidence,
        Usage usage,
        BudgetReport budget,
        StableId traceId,
        StructuredError error
) {
    public AgentResult {
        organizationId = java.util.Objects.requireNonNull(organizationId, "result organization id must not be null");
        executorId = java.util.Objects.requireNonNull(executorId, "result executor id must not be null");
        runId = java.util.Objects.requireNonNull(runId, "result run id must not be null");
        status = java.util.Objects.requireNonNull(status, "result status must not be null");
        if (status == RunState.STARTING || status == RunState.CANCELLING) {
            throw new IllegalArgumentException("result cannot use an in-progress transition state");
        }
        if (summary != null) {
            summary = SdkValidation.redact(SdkValidation.text(summary, "result summary"));
            if (summary.length() > 4096) throw new IllegalArgumentException("result summary is too long");
        }
        artifacts = SdkValidation.list(artifacts, "result artifacts");
        evidence = SdkValidation.list(evidence, "result evidence");
        usage = java.util.Objects.requireNonNull(usage, "result usage must not be null");
        budget = java.util.Objects.requireNonNull(budget, "result budget must not be null");
        traceId = java.util.Objects.requireNonNull(traceId, "result trace id must not be null");
    }

    public static AgentResult rejected(StableId organizationId, StableId executorId, StableId runId,
                                       StableId traceId, StructuredError error) {
        return new AgentResult(organizationId, executorId, runId, RunState.REJECTED, null,
                List.of(), List.of(), Usage.empty(), BudgetReport.empty(), traceId,
                java.util.Objects.requireNonNull(error, "rejection error must not be null"));
    }

    public Map<String, Object> toWire() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("organizationId", organizationId.value());
        result.put("executorId", executorId.value());
        result.put("runId", runId.value());
        result.put("status", status.name());
        result.put("summary", summary == null ? "" : summary);
        result.put("artifacts", artifacts.stream().map(ArtifactRef::toWire).toList());
        result.put("evidence", evidence.stream().map(EvidenceRef::toWire).toList());
        result.put("usage", usage.toWire());
        result.put("budget", budget.toWire());
        result.put("traceId", traceId.value());
        if (error != null) result.put("error", error.toWire());
        return Map.copyOf(result);
    }

    public record ArtifactRef(
            StableId artifactId,
            String mediaType,
            String locationRef,
            String contentDigest,
            long size
    ) {
        public ArtifactRef {
            artifactId = java.util.Objects.requireNonNull(artifactId, "artifact id must not be null");
            mediaType = SdkValidation.text(mediaType, "artifact media type");
            locationRef = SdkValidation.redact(SdkValidation.text(locationRef, "artifact location"));
            if (locationRef.length() > 1024) throw new IllegalArgumentException("artifact location is too long");
            contentDigest = SdkValidation.digest(contentDigest, "artifact digest");
            if (size < 0) throw new IllegalArgumentException("artifact size must not be negative");
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("artifactId", artifactId.value());
            result.put("mediaType", mediaType);
            result.put("locationRef", locationRef);
            result.put("contentDigest", contentDigest);
            result.put("size", size);
            return Map.copyOf(result);
        }
    }

    public record EvidenceRef(StableId evidenceId, String kind, String digest) {
        public EvidenceRef {
            evidenceId = java.util.Objects.requireNonNull(evidenceId, "evidence id must not be null");
            kind = SdkValidation.text(kind, "evidence kind");
            digest = SdkValidation.digest(digest, "evidence digest");
        }

        public Map<String, Object> toWire() {
            return Map.of("evidenceId", evidenceId.value(), "kind", kind, "digest", digest);
        }
    }

    public record Usage(long inputTokens, long outputTokens, BigDecimal cost, String currency) {
        public Usage {
            if (inputTokens < 0 || outputTokens < 0) throw new IllegalArgumentException("token counts must not be negative");
            if (cost != null && cost.signum() < 0) throw new IllegalArgumentException("cost must not be negative");
            if (currency != null) {
                currency = SdkValidation.text(currency, "currency");
                if (currency.length() < 3 || currency.length() > 16) throw new IllegalArgumentException("currency is invalid");
            }
        }

        public static Usage empty() {
            return new Usage(0, 0, null, null);
        }

        public Map<String, Object> toWire() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("inputTokens", inputTokens);
            result.put("outputTokens", outputTokens);
            if (cost != null) result.put("cost", cost);
            if (currency != null) result.put("currency", currency);
            return Map.copyOf(result);
        }
    }

    public record BudgetReport(long usedActions, long actionLimit) {
        public BudgetReport {
            if (usedActions < 0 || actionLimit < 0) throw new IllegalArgumentException("budget counts must not be negative");
        }

        public static BudgetReport empty() {
            return new BudgetReport(0, 0);
        }

        public Map<String, Object> toWire() {
            return Map.of("usedActions", usedActions, "actionLimit", actionLimit);
        }
    }
}
