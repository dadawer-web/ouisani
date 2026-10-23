package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.evidence.ArtifactMetadata;

import java.util.Objects;

/**
 * Read-only boundary for artifact bytes.  SQLite stores only metadata and
 * references; a connector is injected when a caller is allowed to verify or
 * export content.  Replay itself never requires a connector.
 */
@FunctionalInterface
public interface ArtifactContentReader {

    ReadResult read(ArtifactMetadata metadata);

    static ArtifactContentReader unavailable() {
        return metadata -> ReadResult.unavailable();
    }

    enum Status {
        AVAILABLE,
        NOT_FOUND,
        UNAVAILABLE
    }

    record ReadResult(Status status, byte[] content, String reasonCode) {
        public ReadResult {
            status = Objects.requireNonNull(status, "artifact read status must not be null");
            if (status == Status.AVAILABLE && content == null) {
                throw new IllegalArgumentException("available artifact content must not be null");
            }
            content = content == null ? null : content.clone();
            reasonCode = reasonCode == null || reasonCode.isBlank()
                    ? status.name() : reasonCode.trim();
        }

        @Override
        public byte[] content() {
            return content == null ? null : content.clone();
        }

        public static ReadResult available(byte[] content) {
            return new ReadResult(Status.AVAILABLE, content, "CONTENT_AVAILABLE");
        }

        public static ReadResult notFound() {
            return new ReadResult(Status.NOT_FOUND, null, "CONTENT_NOT_FOUND");
        }

        public static ReadResult unavailable() {
            return new ReadResult(Status.UNAVAILABLE, null, "CONTENT_READER_UNAVAILABLE");
        }
    }
}
