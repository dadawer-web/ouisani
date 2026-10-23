package com.ouisani.aios.core.network;

import com.ouisani.aios.core.config.NeuronConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthManagerTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void restoreLocalAuthConfiguration() {
        AuthManager.configure(config(Map.of(
                "profile", "local",
                "auth-mode", "loopback-ephemeral",
                "session-ttl-seconds", "60"
        )));
    }

    @Test
    void localProfileAcceptsOnlyAnIssuedSessionCookie() {
        AuthManager.configure(config(Map.of(
                "profile", "local",
                "auth-mode", "loopback-ephemeral",
                "session-ttl-seconds", "60"
        )));
        AuthManager manager = AuthManager.instance();

        LocalSessionManager.IssuedSession issued = manager.issueSession("local-user");
        assertNotNull(issued.token());
        assertTrue(manager.verifyRequest(null, issued.token()));
        assertFalse(manager.verifyRequest("Bearer wrong", null));
        assertFalse(manager.verifyRequest(null, "wrong"));
        assertTrue(manager.acceptsAnonymousLocalSession());
    }

    @Test
    void teamProfileRequiresConfiguredBearerIdentityForBootstrap() {
        AuthManager.configure(config(Map.of(
                "profile", "team",
                "auth-mode", "token",
                "gateway-secret", "team-secret",
                "formal-identity", "team-operator",
                "session-ttl-seconds", "600"
        )));
        AuthManager manager = AuthManager.instance();

        assertFalse(manager.acceptsAnonymousLocalSession());
        assertTrue(manager.verifyRequest("Bearer team-secret", null));
        assertFalse(manager.verifyRequest("Bearer wrong", null));
    }

    private NeuronConfig config(Map<String, String> values) {
        return NeuronConfig.fromSources(values, Map.of(), Map.of(), tempDir, tempDir, 21);
    }
}
