package com.ouisani.aios.core.controlplane.api.v1;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** Keeps DTO mapping separate from domain/persistence implementation types. */
class ApiV1ContractArchitectureTest {

    @Test
    void publicDtosExposeNoDomainOrPersistenceComponents() {
        Set<Class<?>> types = Set.of(
                ApiError.class, ApiErrorResponse.class, ApiCommandMetadata.class,
                ApiCursor.class, ApiPage.class, ApiEventDto.class,
                ApiV1ResourceDtos.Capability.class, ApiV1ResourceDtos.Executor.class,
                ApiV1ResourceDtos.Organization.class, ApiV1ResourceDtos.Role.class,
                ApiV1ResourceDtos.AgentProfile.class, ApiV1ResourceDtos.ExecutorAssignment.class,
                ApiV1ResourceDtos.ResourceSpace.class, ApiV1ResourceDtos.Policy.class,
                ApiV1ResourceDtos.Mission.class, ApiV1ResourceDtos.PlanVersion.class,
                ApiV1ResourceDtos.Run.class, ApiV1ResourceDtos.Approval.class,
                ApiV1ResourceDtos.Artifact.class);
        for (Class<?> type : types) {
            for (RecordComponent component : type.getRecordComponents()) {
                String name = component.getType().getName();
                assertFalse(name.startsWith("com.ouisani.aios.core.controlplane.domain."),
                        type.getName() + "." + component.getName());
                assertFalse(name.startsWith("com.ouisani.aios.core.persistence."),
                        type.getName() + "." + component.getName());
                assertFalse(name.contains("Connection") || name.contains("Repository"),
                        type.getName() + "." + component.getName());
            }
        }
    }
}
