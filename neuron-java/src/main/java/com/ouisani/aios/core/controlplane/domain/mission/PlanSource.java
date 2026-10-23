package com.ouisani.aios.core.controlplane.domain.mission;

/** Provenance of a PlanVersion; the application does not require an LLM. */
public enum PlanSource {
    TEMPLATE,
    IMPORTED,
    PLANNER
}
