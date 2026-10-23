package com.ouisani.aios.core.controlplane.integration;

import com.ouisani.aios.core.workspace.ProjectWorkspaceManager;
import com.ouisani.aios.core.controlplane.domain.resource.PolicyLease;
import com.ouisani.aios.core.controlplane.domain.resource.ResourceSpace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Objects;

/**
 * File-system leaf for a ResourceSpace.  It performs real local I/O only
 * after the caller presents a matching, unexpired PolicyLease.
 */
public final class FileResourceConnector {

    private final ResourceSpace resourceSpace;
    private final Path root;
    private final Path realRoot;

    public FileResourceConnector(ResourceSpace resourceSpace) {
        this(resourceSpace, pathFrom(resourceSpace));
    }

    public FileResourceConnector(ResourceSpace resourceSpace, Path root) {
        this.resourceSpace = Objects.requireNonNull(resourceSpace,
                "resource space must not be null");
        if (!"file".equalsIgnoreCase(resourceSpace.connectorType())) {
            throw new IllegalArgumentException("resource connector type is not file");
        }
        this.root = Objects.requireNonNull(root, "file root must not be null")
                .toAbsolutePath().normalize();
        try {
            if (!Files.isDirectory(this.root, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("file resource root must be a directory");
            }
            this.realRoot = this.root.toRealPath();
        } catch (IOException failure) {
            throw new IllegalArgumentException("file resource root is unavailable", failure);
        }
    }

    /**
     * Adapts the physical root already owned by the legacy ProjectWorkspace/VFS
     * boundary.  Mounts, VFS namespaces and workspace lifecycle remain owned by
     * {@link ProjectWorkspaceManager}; this connector only applies the policy
     * lease to file operations below that existing physical root.
     */
    public static FileResourceConnector fromProjectWorkspace(
            ResourceSpace resourceSpace, ProjectWorkspaceManager.ProjectWorkspace workspace) {
        Objects.requireNonNull(workspace, "project workspace must not be null");
        Path workspaceRoot = Path.of(workspace.physicalRoot()).toAbsolutePath().normalize();
        Path declaredRoot = Path.of(resourceSpace.rootLocator()).toAbsolutePath().normalize();
        if (!workspaceRoot.equals(declaredRoot)) {
            throw new IllegalArgumentException(
                    "resource root must match project workspace physical root");
        }
        return new FileResourceConnector(resourceSpace, workspaceRoot);
    }

    public AccessResult<String> readText(String relativePath, PolicyLease lease, Instant at) {
        AccessResult<Void> authorization = authorize("read", lease, at);
        if (!authorization.allowed()) return authorization.map(null);
        Path target = secureTarget(relativePath, false);
        if (target == null) return AccessResult.denied("PATH_NOT_ALLOWED");
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return AccessResult.notFound("FILE_NOT_FOUND");
        }
        try {
            return AccessResult.allowed(Files.readString(target, StandardCharsets.UTF_8));
        } catch (IOException | SecurityException failure) {
            return AccessResult.failure("FILE_READ_FAILED");
        }
    }

    /** Reads bytes transiently for connector-owned digest verification. */
    public AccessResult<byte[]> readBytes(String relativePath, PolicyLease lease, Instant at) {
        AccessResult<Void> authorization = authorize("read", lease, at);
        if (!authorization.allowed()) return authorization.map(null);
        Path target = secureTarget(relativePath, false);
        if (target == null) return AccessResult.denied("PATH_NOT_ALLOWED");
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return AccessResult.notFound("FILE_NOT_FOUND");
        }
        try {
            return AccessResult.allowed(Files.readAllBytes(target));
        } catch (IOException | SecurityException failure) {
            return AccessResult.failure("FILE_READ_FAILED");
        }
    }

    public ResourceSpace resourceSpace() {
        return resourceSpace;
    }

    public AccessResult<Void> writeText(String relativePath, String content,
                                        PolicyLease lease, Instant at) {
        Objects.requireNonNull(content, "file content must not be null");
        AccessResult<Void> authorization = authorize("write", lease, at);
        if (!authorization.allowed()) return authorization;
        Path target = secureTarget(relativePath, true);
        if (target == null) return AccessResult.denied("PATH_NOT_ALLOWED");
        try {
            Files.writeString(target, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            return AccessResult.allowed(null);
        } catch (IOException | SecurityException failure) {
            return AccessResult.failure("FILE_WRITE_FAILED");
        }
    }

    private AccessResult<Void> authorize(String operation, PolicyLease lease, Instant at) {
        if (lease == null || at == null) return AccessResult.denied("LEASE_REQUIRED");
        if (!resourceSpace.organizationId().equals(lease.organizationId())
                || !resourceSpace.resourceSpaceId().equals(lease.resourceSpace().resourceSpaceId())) {
            return AccessResult.denied("LEASE_RESOURCE_MISMATCH");
        }
        if (!lease.allows(operation, at)) return AccessResult.denied("LEASE_NOT_ALLOWED");
        if ("write".equals(operation)
                && (resourceSpace.readOnly() || !resourceSpace.writeAllowed())) {
            return AccessResult.denied("RESOURCE_READ_ONLY");
        }
        return AccessResult.allowed(null);
    }

    private Path secureTarget(String relativePath, boolean forWrite) {
        if (relativePath == null || relativePath.isBlank() || relativePath.indexOf('\0') >= 0) {
            return null;
        }
        final Path relative;
        try {
            relative = Path.of(relativePath);
        } catch (InvalidPathException failure) {
            return null;
        }
        if (relative.isAbsolute()) return null;
        // Keep the connector boundary explicit.  Even an in-root "a/../b"
        // is rejected rather than normalized, so callers cannot smuggle a
        // traversal-shaped path through a future policy or audit layer.
        if (containsParentTraversal(relative) || containsSymbolicLink(relative)) return null;
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root) || prohibited(candidate)) return null;
        try {
            if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                Path real = candidate.toRealPath();
                return real.startsWith(realRoot) ? real : null;
            }
            if (!forWrite) return null;
            Path parent = candidate.getParent();
            if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return null;
            Path realParent = parent.toRealPath();
            if (!realParent.startsWith(realRoot)) return null;
            Path fileName = candidate.getFileName();
            return fileName == null ? null : realParent.resolve(fileName).normalize();
        } catch (IOException | SecurityException failure) {
            return null;
        }
    }

    private boolean containsParentTraversal(Path relative) {
        for (Path part : relative) {
            if ("..".equals(part.toString())) return true;
        }
        return false;
    }

    /** Reject symlinks in every existing component, including in-root links. */
    private boolean containsSymbolicLink(Path relative) {
        Path current = root;
        for (Path part : relative) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) return true;
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) break;
        }
        return false;
    }

    private boolean prohibited(Path candidate) {
        Path relative = root.relativize(candidate);
        String normalized = relative.toString().replace('\\', '/');
        for (String range : resourceSpace.prohibitedRanges()) {
            String prohibited = range.replace('\\', '/');
            if (normalized.equals(prohibited) || normalized.startsWith(prohibited + "/")) {
                return true;
            }
        }
        return false;
    }

    private static Path pathFrom(ResourceSpace resourceSpace) {
        Objects.requireNonNull(resourceSpace, "resource space must not be null");
        try {
            return Path.of(resourceSpace.rootLocator());
        } catch (InvalidPathException failure) {
            throw new IllegalArgumentException("resource root locator is invalid", failure);
        }
    }

    public enum Outcome {
        ALLOWED,
        DENIED,
        NOT_FOUND,
        FAILURE
    }

    public record AccessResult<T>(Outcome outcome, T value, String code) {
        public AccessResult {
            outcome = Objects.requireNonNull(outcome, "access outcome must not be null");
            code = Objects.requireNonNull(code, "access result code must not be null");
            if (outcome == Outcome.ALLOWED && !"ALLOWED".equals(code)) {
                throw new IllegalArgumentException("allowed result must use ALLOWED code");
            }
        }

        public boolean allowed() {
            return outcome == Outcome.ALLOWED;
        }

        private <U> AccessResult<U> map(U mapped) {
            return new AccessResult<>(outcome, mapped, code);
        }

        private static <T> AccessResult<T> allowed(T value) {
            return new AccessResult<>(Outcome.ALLOWED, value, "ALLOWED");
        }

        private static <T> AccessResult<T> denied(String code) {
            return new AccessResult<>(Outcome.DENIED, null, code);
        }

        private static <T> AccessResult<T> notFound(String code) {
            return new AccessResult<>(Outcome.NOT_FOUND, null, code);
        }

        private static <T> AccessResult<T> failure(String code) {
            return new AccessResult<>(Outcome.FAILURE, null, code);
        }
    }
}
