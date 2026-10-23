package com.ouisani.aios.core.controlplane.domain.message;

/** Versioned, typed payload boundary; raw object graphs never cross it. */
public sealed interface AgentMessagePayload
        permits TaskHandoffPayload, ResultPayload, QuestionPayload,
        AnswerPayload, ControlPayload {

    String payloadType();
}
