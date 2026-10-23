package com.ouisani.aios.core.controlplane.domain.message;

/** Structured control signal; no executable command body is carried. */
public record ControlPayload(String command, String reason) implements AgentMessagePayload {

    public static final String TYPE = "control.v1";
    public static final String POISON_PILL = "POISON_PILL";

    public ControlPayload {
        command = TaskHandoffPayload.safeText(command, "control command", 128);
        reason = TaskHandoffPayload.safeText(reason, "control reason", 1000);
    }

    @Override
    public String payloadType() {
        return TYPE;
    }
}
