package com.ouisani.aios.core.a2a;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps remote A2A transport and callback handling behind one boundary. */
class A2aRemoteIngressArchitectureTest {

    @Test
    void federationDelegatesHttpIoToBoundedTransportAndDoesNotCreateRawClient() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java"));
        assertTrue(source.contains("sendOverHttp"));
        assertTrue(source.contains("remoteTransport().send"));
        assertFalse(source.contains("HttpClient.newHttpClient"));
        assertFalse(source.contains("Thread.startVirtualThread"));
        assertFalse(source.contains("HttpRequest.newBuilder"));
    }

    @Test
    void managementRouteUsesStrictRemoteCallbackBoundary() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/ManagementRoutes.java"));
        assertTrue(source.contains("handleIncomingRemoteMessage"));
        assertTrue(source.contains("X-A2A-Signature"));
        assertTrue(source.contains("trustAnchorRef"));
        assertFalse(source.contains("handleIncomingMessage(message)"));
    }

    @Test
    void transportDoesNotBuildCredentialsIntoUrl() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aRemoteHttpTransport.java"));
        assertTrue(source.contains("getQuery()"));
        assertTrue(source.contains("getUserInfo()"));
        assertFalse(source.contains("?token="));
        assertFalse(source.contains("Authorization"));
    }

    @Test
    void remoteBoundaryUsesDurableRepositoryAndHmacProof() throws Exception {
        String federation = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java"));
        String sender = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/StructuredA2aRemoteSender.java"));
        String repository = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/SqliteA2aRemoteBoundaryRepository.java"));
        assertTrue(federation.contains("beginEvent"));
        assertTrue(federation.contains("verifyRemoteTrust"));
        assertTrue(federation.contains("A2A_SIGNATURE_INVALID"));
        assertTrue(sender.contains("AgentMessageService"));
        assertTrue(sender.contains("beginEvent"));
        assertTrue(sender.contains("sendStructuredTransport"));
        assertTrue(sender.contains("AGENT_MESSAGE"));
        assertFalse(sender.contains("import com.ouisani.aios.core.team.MailMessage"));
        assertFalse(sender.contains("new MailMessage"));
        assertTrue(federation.contains("A2A_CANONICAL_EGRESS_REQUIRED"));
        assertTrue(repository.contains("a2a_remote_events"));
        assertTrue(repository.contains("a2a_remote_nodes"));
        assertTrue(repository.contains("A2A_EVENT_ID_REUSED_ACROSS_SCOPE"));
    }

    @Test
    void defaultServerCompositionMountsCanonicalIngressExplicitly() throws Exception {
        String composition = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/controlplane/integration/ControlPlaneGatewayComposition.java"));
        String server = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/network/SyscallServer.java"));
        assertTrue(composition.contains("new AgentMessageService("));
        assertTrue(composition.contains("new StructuredA2aMessageIngress(agentMessages, artifacts)"));
        assertTrue(composition.contains("ArtifactEvidenceApplicationService artifacts"));
        assertTrue(composition.contains("new StructuredA2aRemoteSender("));
        assertTrue(composition.contains("configureStructuredA2aRemoteSender("));
        assertTrue(composition.contains("clearStructuredA2aRemoteSender("));
        assertTrue(composition.contains("configureRemoteBoundary("));
        assertTrue(composition.contains("new SqliteA2aRemoteBoundaryRepository(database)"));
        assertTrue(composition.contains("clearStructuredMessageIngress(structuredA2aIngress)"));
        assertTrue(server.contains("controlPlaneComposition.mountStructuredA2aIngress()"));
    }

    @Test
    void broadcastSenderHasNoDirectLegacyTeamRegistryWrite() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ouisani/aios/core/a2a/A2aFederation.java"));
        assertTrue(source.contains("private void broadcastToLocalAgents"));
        assertTrue(source.contains("ingestStructuredMessage(message)"));
        assertTrue(source.contains("A2A_CANONICAL_CONTEXT_REQUIRED"));
        assertFalse(source.contains("TeamRegistry.getInstance().broadcast"));
        assertFalse(source.contains("MailMessage.MessageType"));
    }
}
