package com.ouisani.aios.core.team;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exact boundary proof for the old in-process AgentMailbox delivery leaf. */
class AgentMailboxCanonicalBoundaryTest {

    @Test
    void bareMailMessageIsDeniedBeforeQueueMutation() {
        AgentMailbox mailbox = new AgentMailbox("mailbox-boundary-target");
        MailMessage message = message("mailbox-boundary-source", "mailbox-boundary-target");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> mailbox.deliver(message));

        assertEquals("AGENT_MAILBOX_CANONICAL_CONTEXT_REQUIRED", failure.getMessage());
        assertTrue(mailbox.isEmpty());
        assertNull(mailbox.checkNext());
    }

    @Test
    void canonicalProjectionIsAcceptedOnlyForMatchingReceiverAndSource() {
        AgentMailbox mailbox = new AgentMailbox("mailbox-canonical-target");
        MailMessage message = message("mailbox-canonical-source", "mailbox-canonical-target");
        AgentMailbox.CanonicalDelivery context = new AgentMailbox.CanonicalDelivery(
                "message-canonical-mailbox", "org-canonical-mailbox", "run-canonical-mailbox",
                "mailbox-canonical-source", "mailbox-canonical-target", 3);

        assertTrue(mailbox.deliverCanonical(message, context));
        assertEquals(message, mailbox.checkNext());
    }

    @Test
    void mismatchedCanonicalProjectionCannotQueueOrBecomeASecondDelivery() {
        AgentMailbox mailbox = new AgentMailbox("mailbox-mismatch-target");
        MailMessage message = message("mailbox-mismatch-source", "mailbox-mismatch-target");
        AgentMailbox.CanonicalDelivery wrongSource = new AgentMailbox.CanonicalDelivery(
                "message-mismatch-mailbox", "org-mismatch-mailbox", "run-mismatch-mailbox",
                "different-source", "mailbox-mismatch-target", 1);

        assertTrue(!mailbox.deliverCanonical(message, wrongSource));
        assertTrue(mailbox.isEmpty());
        assertNull(mailbox.checkNext());
    }

    @Test
    void canonicalDeliveryRejectsSelfTargetAtMailboxBoundary() {
        AgentMailbox mailbox = new AgentMailbox("same-agent");
        MailMessage message = message("same-agent", "same-agent");
        AgentMailbox.CanonicalDelivery selfTarget = new AgentMailbox.CanonicalDelivery(
                "message-self-mailbox", "org-self-mailbox", "run-self-mailbox",
                "same-agent", "same-agent", 1);

        assertTrue(!mailbox.deliverCanonical(message, selfTarget));
        assertTrue(mailbox.isEmpty());
        assertNull(mailbox.checkNext());
    }

    private static MailMessage message(String sender, String receiver) {
        return new MailMessage(sender, receiver, MailMessage.MessageType.STATUS_UPDATE,
                "canonical mailbox payload");
    }
}
