package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.controlplane.application.ArtifactContentVerifier;
import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * File ResourceSpace implementation of the verification port.  Bytes are
 * read only transiently through the connector, hashed, and never persisted by
 * the control-plane metadata repository.
 *
 * <p>The location form is {@code resource://&lt;resourceSpaceId&gt;/&lt;relative-path&gt;}.
 * Path traversal and symlink checks remain owned by FileResourceConnector.</p>
 */
public final class FileArtifactContentVerifier implements ArtifactContentVerifier {

    private final FileResourceConnector connector;
    private final PolicyLease lease;
    private final Clock clock;

    public FileArtifactContentVerifier(FileResourceConnector connector,
                                       PolicyLease lease,
                                       Clock clock) {
        this.connector = Objects.requireNonNull(connector, "file connector must not be null");
        this.lease = Objects.requireNonNull(lease, "resource policy lease must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public Verification verify(ArtifactMetadata metadata) {
        Objects.requireNonNull(metadata, "artifact metadata must not be null");
        ParsedLocation location = parse(metadata.locationRef());
        if (location == null) return Verification.gap("LOCATION_REF_INVALID");
        if (!connector.resourceSpace().resourceSpaceId().equals(location.resourceSpaceId())) {
            return Verification.gap("RESOURCE_SPACE_MISMATCH");
        }
        FileResourceConnector.AccessResult<byte[]> result = connector.readBytes(
                location.relativePath(), lease, clock.instant());
        if (!result.allowed()) return Verification.gap(result.code());
        byte[] bytes = result.value();
        if (bytes == null) return Verification.gap("CONTENT_MISSING");
        if (bytes.length != metadata.size()) return Verification.gap("SIZE_MISMATCH");
        String digest = sha256(bytes);
        return digest.equalsIgnoreCase(metadata.contentDigest())
                ? Verification.verifiedResult()
                : Verification.gap("DIGEST_MISMATCH");
    }

    private static ParsedLocation parse(String value) {
        final String prefix = "resource://";
        if (value == null || !value.startsWith(prefix)) return null;
        String remainder = value.substring(prefix.length());
        int slash = remainder.indexOf('/');
        if (slash <= 0 || slash == remainder.length() - 1) return null;
        try {
            return new ParsedLocation(new StableId(remainder.substring(0, slash)),
                    remainder.substring(slash + 1));
        } catch (IllegalArgumentException failure) {
            return null;
        }
    }

    private static String sha256(byte[] content) {
        try {
            return "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private record ParsedLocation(StableId resourceSpaceId, String relativePath) {
        private ParsedLocation {
            Objects.requireNonNull(resourceSpaceId);
            if (relativePath == null || relativePath.isBlank()) {
                throw new IllegalArgumentException("artifact relative path must not be blank");
            }
        }
    }
}
