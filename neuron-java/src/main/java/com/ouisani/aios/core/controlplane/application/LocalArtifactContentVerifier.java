package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.SchemaVersion;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyDecision;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.PolicySetRef;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpaceRef;
import com.ouisani.aios.core.controlplane.integration.FileArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.integration.FileResourceConnector;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * Composition-owned verifier for local file ResourceSpaces.
 *
 * <p>Adapter results may report a {@code resource://space/path} reference or
 * an absolute path returned by an independent local worker.  The latter is
 * accepted only when it is below the exact persisted ResourceSpace root.  The
 * connector still owns traversal, symlink and file-type checks; no bytes are
 * persisted by this verifier.</p>
 */
public final class LocalArtifactContentVerifier implements ArtifactContentVerifier {

    private static final Duration VERIFICATION_WINDOW = Duration.ofMinutes(1);
    private final ResourceSpaceApplicationService resources;
    private final Clock clock;

    public LocalArtifactContentVerifier(ResourceSpaceApplicationService resources, Clock clock) {
        this.resources = Objects.requireNonNull(resources, "resource service must not be null");
        this.clock = Objects.requireNonNull(clock, "artifact verifier clock must not be null");
    }

    @Override
    public Verification verify(ArtifactMetadata metadata) {
        Objects.requireNonNull(metadata, "artifact metadata must not be null");
        if (metadata.resourceSpaceId() == null) {
            return Verification.gap("RESOURCE_SPACE_REQUIRED");
        }
        ResourceSpace resource = resources.findResourceSpace(metadata.resourceSpaceId())
                .map(ResourceSpaceRepository.VersionedResourceSpace::value).orElse(null);
        if (resource == null) return Verification.gap("RESOURCE_SPACE_NOT_FOUND");
        if (!resource.organizationId().equals(metadata.organizationId())) {
            return Verification.gap("RESOURCE_ORGANIZATION_MISMATCH");
        }
        if (!"file".equalsIgnoreCase(resource.connectorType())) {
            return Verification.gap("ARTIFACT_VERIFIER_UNSUPPORTED_CONNECTOR");
        }

        ParsedLocation location = resolveLocation(metadata, resource);
        if (location == null) return Verification.gap("LOCATION_OUTSIDE_RESOURCE_SPACE");
        try {
            FileResourceConnector connector = new FileResourceConnector(resource);
            Instant now = clock.instant();
            // This lease is an internal, bounded integrity-read capability. It
            // is not exposed to callers and is never reused for user actions.
            PolicyLease verificationLease = new PolicyLease(
                    new StableId("artifact-integrity-" + metadata.artifactId().value()),
                    metadata.organizationId(), metadata.runId(),
                    new ResourceSpaceRef(resource.resourceSpaceId()),
                    new PolicySetRef(new StableId("artifact-integrity-verifier"), 1),
                    Set.of("read"), now.minusNanos(1), now.plus(VERIFICATION_WINDOW),
                    PolicyDecision.ALLOW);
            ArtifactMetadata normalized = new ArtifactMetadata(metadata.artifactId(),
                    metadata.organizationId(), metadata.runId(), metadata.producerAgentId(),
                    metadata.producerExecutorId(), metadata.mediaType(),
                    metadata.schemaVersion() == null ? SchemaVersion.V1_0 : metadata.schemaVersion(),
                    "resource://" + resource.resourceSpaceId().value() + "/" + location.relativePath(),
                    metadata.contentDigest(), metadata.size(), metadata.createdAt(),
                    metadata.inputRefs(), metadata.resourceSpaceId(), metadata.retentionPolicy());
            return new FileArtifactContentVerifier(connector, verificationLease, clock)
                    .verify(normalized);
        } catch (IllegalArgumentException | SecurityException failure) {
            return Verification.gap("ARTIFACT_CONTENT_UNAVAILABLE");
        }
    }

    private static ParsedLocation resolveLocation(ArtifactMetadata metadata,
                                                  ResourceSpace resource) {
        String value = metadata.locationRef();
        String prefix = "resource://" + resource.resourceSpaceId().value() + "/";
        if (value.startsWith(prefix) && value.length() > prefix.length()) {
            return new ParsedLocation(value.substring(prefix.length()));
        }
        if (value.startsWith("resource://")) return null;
        final Path absolute;
        final Path root;
        try {
            absolute = Path.of(value).toAbsolutePath().normalize();
            root = Path.of(resource.rootLocator()).toAbsolutePath().normalize();
        } catch (InvalidPathException failure) {
            return null;
        }
        if (!absolute.isAbsolute() || !absolute.startsWith(root)
                || absolute.equals(root)) return null;
        Path relative = root.relativize(absolute);
        if (relative.toString().isBlank()) return null;
        return new ParsedLocation(relative.toString());
    }

    private record ParsedLocation(String relativePath) {
        private ParsedLocation {
            if (relativePath == null || relativePath.isBlank()) {
                throw new IllegalArgumentException("artifact relative path must not be blank");
            }
        }
    }
}
