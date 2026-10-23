package com.ouisani.aios.core.controlplane.domain.message;

/** Minimal version-one message kinds exchanged by AgentInstances. */
public enum AgentMessageType {
    TASK_HANDOFF,
    RESULT,
    QUESTION,
    ANSWER,
    CONTROL
}
