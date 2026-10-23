package com.ouisani.aios.core.controlplane.domain.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ControlPlaneCommonTest {

    @Test
    void stableIdRejectsMissingOrDisplayLikeValues() {
        assertThrows(NullPointerException.class, () -> new StableId(null));
        assertThrows(IllegalArgumentException.class, () -> new StableId(""));
        assertThrows(IllegalArgumentException.class, () -> new StableId("display name"));
        assertThrows(IllegalArgumentException.class, () -> new StableId(" org-1"));
        assertEquals(new StableId("org-1"), StableId.parse("org-1"));
    }

    @Test
    void schemaVersionIsValidatedAndComparedWithoutMutation() {
        assertThrows(IllegalArgumentException.class, () -> new SchemaVersion(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SchemaVersion(1, -1));
        assertThrows(IllegalArgumentException.class, () -> SchemaVersion.parse("1"));
        assertEquals(SchemaVersion.V1_0, SchemaVersion.parse("1.0"));
        assertTrue(new SchemaVersion(1, 2).isCompatibleWith(new SchemaVersion(1, 1)));
        assertFalse(new SchemaVersion(2, 0).isCompatibleWith(new SchemaVersion(1, 9)));
    }

    @Test
    void valueObjectsAreImmutableValues() {
        StableId id = new StableId("executor-1");
        SchemaVersion version = new SchemaVersion(1, 3);
        assertEquals("executor-1", id.value());
        assertEquals("1.3", version.toString());
        assertEquals(id, new StableId("executor-1"));
        assertEquals(version, new SchemaVersion(1, 3));
    }
}
