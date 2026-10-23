package com.ouisani.aios.core.controlplane.application;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Transport-neutral Mission console port.  HTTP routes depend on this port,
 * not on the legacy JSON singleton; a repository-backed implementation can be
 * installed without changing the route contract.
 */
public interface MissionRoutePort {

    List<?> list();

    Optional<?> find(String missionId);

    Optional<?> create(CreateRequest request);

    Optional<?> update(UpdateRequest request);

    Optional<?> attachRun(String missionId, String runId);

    Optional<?> addKnowledge(KnowledgeRequest request);

    Optional<?> addApproval(ApprovalRequest request);

    boolean resolveApproval(String requestId);

    Optional<?> complete(String missionId, String completionReport);

    record CreateRequest(String goal, String currentState, String nextStep, String status) {
        public CreateRequest {
            goal = nullableText(goal);
            currentState = nullableText(currentState);
            nextStep = nullableText(nextStep);
            status = nullableText(status);
        }
    }

    record UpdateRequest(String missionId, String goal, String currentState, String nextStep,
                         String status, Long nextTriggerAt, String nextTriggerEvent,
                         String completionReport) {
        public UpdateRequest {
            missionId = requiredText(missionId, "mission id");
            goal = nullableText(goal);
            currentState = nullableText(currentState);
            nextStep = nullableText(nextStep);
            status = nullableText(status);
            nextTriggerEvent = nullableText(nextTriggerEvent);
            completionReport = nullableText(completionReport);
        }
    }

    record KnowledgeRequest(String missionId, String kind, String title, String summary,
                            String source) {
        public KnowledgeRequest {
            missionId = requiredText(missionId, "mission id");
            kind = nullableText(kind);
            title = nullableText(title);
            summary = nullableText(summary);
            source = nullableText(source);
        }
    }

    record ApprovalRequest(String missionId, String requestId, String action, String toolName,
                           String target, String workflowId, String traceId) {
        public ApprovalRequest {
            missionId = requiredText(missionId, "mission id");
            requestId = nullableText(requestId);
            action = nullableText(action);
            toolName = nullableText(toolName);
            target = nullableText(target);
            workflowId = nullableText(workflowId);
            traceId = nullableText(traceId);
        }
    }

    private static String requiredText(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException(field + " must not be blank or padded");
        }
        return result;
    }

    private static String nullableText(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
