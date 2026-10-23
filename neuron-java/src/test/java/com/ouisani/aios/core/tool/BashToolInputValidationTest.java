package com.ouisani.aios.core.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class BashToolInputValidationTest {

    @Test
    void blankCommandIsRejectedBeforePermissionChecks() {
        assertThrows(IllegalArgumentException.class, () -> new BashTool.Input("   "));
        assertThrows(IllegalArgumentException.class, () -> new BashTool.Input(null));
    }
}
