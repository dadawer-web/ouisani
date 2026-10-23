package com.ouisani.aios.sdk.v1;

import com.ouisani.aios.sdk.v1.reference.ReferenceExecutor;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Minimal compile/run example a downstream Maven user can copy without internal dependencies. */
class JavaSdkMavenExampleTest {
    @Test
    void structuredTextExecutorCanStartAndReturnAnArtifact() {
        ReferenceExecutor executor = ReferenceExecutor.text("maven-example-executor");
        StableId runId = new StableId("maven-example-run");
        RunnerContext context = SdkTestFixtures.context(new StableId("maven-example-executor"), runId,
                SdkTestFixtures.NOW, SdkTestFixtures.activeLease(runId), Map.of("text", "example"));

        assertEquals(OperationStatus.ACCEPTED, executor.start(context).status());
        AgentResult result = executor.execute(SdkTestFixtures.ORG, runId);
        assertEquals(RunState.SUCCEEDED, result.status());
        assertFalse(result.artifacts().isEmpty());
        assertEquals("text/plain", result.artifacts().get(0).mediaType());
    }
}
