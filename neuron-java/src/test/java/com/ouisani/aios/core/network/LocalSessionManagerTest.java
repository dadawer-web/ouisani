package com.ouisani.aios.core.network;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalSessionManagerTest {

    @Test
    void issuesOpaqueShortLivedSessionsAndRejectsExpiredOrRevokedTokens() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LocalSessionManager manager = new LocalSessionManager(Duration.ofSeconds(60), clock, new java.security.SecureRandom());

        LocalSessionManager.IssuedSession first = manager.issue("local-user");
        LocalSessionManager.IssuedSession second = manager.issue("local-user");
        assertNotEquals(first.token(), second.token());
        assertTrue(manager.verify(first.token()));
        assertTrue(manager.revoke(first.token()));
        assertFalse(manager.verify(first.token()));

        clock.advance(Duration.ofSeconds(61));
        assertFalse(manager.verify(second.token()));
        assertFalse(manager.verify("not-a-session"));
    }

    @Test
    void rejectsUnsafeTtl() {
        MutableClock clock = new MutableClock(Instant.EPOCH);
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new LocalSessionManager(Duration.ofSeconds(LocalSessionManager.MAX_TTL_SECONDS + 1),
                        clock, new java.security.SecureRandom()));
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void advance(Duration amount) {
            current = current.plus(amount);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
