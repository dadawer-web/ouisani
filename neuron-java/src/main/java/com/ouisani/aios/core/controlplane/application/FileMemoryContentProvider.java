package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.common.StableId;
import com.ouisani.aios.core.controlplane.domain.memory.MemoryContentProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Local durable content provider for governed Memory.
 *
 * <p>SQLite keeps only metadata and this provider keeps UTF-8 bodies below a
 * configured data root.  Organization and memory IDs are encoded before they
 * become path segments, and every read verifies the digest recorded in the
 * reference.  Tombstoning moves content into a retention area; it never
 * claims that an unreachable body was deleted.</p>
 */
public final class FileMemoryContentProvider implements MemoryContentProvider {

    private static final String PREFIX = "memory-file:v1/";
    private static final int MAX_CONTENT_BYTES = 16 * 1024 * 1024;

    private final Path root;
    private final Path tombstoneRoot;

    public FileMemoryContentProvider(Path root) {
        this.root = Objects.requireNonNull(root, "memory content root must not be null")
                .toAbsolutePath().normalize();
        this.tombstoneRoot = this.root.resolve(".tombstones").normalize();
        try {
            Files.createDirectories(this.root);
            if (!tombstoneRoot.startsWith(this.root)) {
                throw new IllegalArgumentException("memory tombstone root escaped content root");
            }
        } catch (IOException failure) {
            throw new IllegalStateException("memory content root is not writable", failure);
        }
    }

    @Override
    public String providerName() {
        return "filesystem-memory-content-v1";
    }

    /** Stores one UTF-8 body and returns an immutable, digest-bound reference. */
    public String storeText(StableId organizationId, StableId memoryId, String content) {
        Objects.requireNonNull(organizationId, "memory organization id must not be null");
        Objects.requireNonNull(memoryId, "memory id must not be null");
        Objects.requireNonNull(content, "memory content must not be null");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_CONTENT_BYTES) {
            throw new IllegalArgumentException("memory content exceeds the local provider limit");
        }
        String digest = digest(bytes);
        String reference = reference(organizationId, memoryId, digest);
        Path target = pathFor(reference);
        try {
            Files.createDirectories(target.getParent());
            if (Files.exists(target)) {
                verify(target, digest);
                return reference;
            }
            Path temporary = Files.createTempFile(target.getParent(), ".pending-", ".memory");
            try {
                Files.write(temporary, bytes);
                moveAtomically(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return reference;
        } catch (IOException failure) {
            throw new IllegalStateException("memory content could not be stored", failure);
        }
    }

    /** Reads and verifies one provider reference. */
    public String readText(String contentRef) {
        ParsedReference reference = parse(contentRef);
        Path target = pathFor(reference);
        try {
            if (!Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("memory content is not available");
            }
            byte[] bytes = Files.readAllBytes(target);
            verify(bytes, reference.digest());
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("memory content could not be read", failure);
        }
    }

    @Override
    public void retain(String contentRef) {
        // A metadata record may legitimately point at an Artifact or another
        // externally-owned provider.  Accepting that opaque reference does
        // not claim that this local provider has the body; the status is
        // surfaced separately and reads remain an evidence gap until the
        // owning connector is mounted.  Local memory-file references are
        // always verified byte-for-byte here.
        if (isLocalReference(contentRef)) {
            readText(contentRef);
            return;
        }
        validateExternalReference(contentRef);
    }

    @Override
    public String verificationStatus(String contentRef) {
        return isLocalReference(contentRef)
                ? "VERIFIED_LOCAL_DIGEST" : "REFERENCE_ONLY_UNMOUNTED";
    }

    @Override
    public void tombstone(String contentRef) {
        ParsedReference reference = parse(contentRef);
        Path target = pathFor(reference);
        try {
            if (!Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("memory content is not available for tombstone");
            }
            verify(target, reference.digest());
            Files.createDirectories(tombstoneRoot);
            Path retained = tombstoneRoot.resolve(digest(contentRef.getBytes(StandardCharsets.UTF_8))
                    .substring("sha256:".length()) + ".memory").normalize();
            if (!retained.startsWith(tombstoneRoot)) {
                throw new IllegalStateException("memory tombstone path escaped retention root");
            }
            if (Files.notExists(retained)) moveAtomically(target, retained);
        } catch (IOException failure) {
            throw new IllegalStateException("memory content tombstone failed", failure);
        }
    }

    public Path root() {
        return root;
    }

    public boolean isLocalReference(String contentRef) {
        return contentRef != null && contentRef.startsWith(PREFIX);
    }

    private String reference(StableId organizationId, StableId memoryId, String digest) {
        return PREFIX + encode(organizationId.value()) + "/" + encode(memoryId.value())
                + "/" + digest.substring("sha256:".length());
    }

    private Path pathFor(String contentRef) {
        return pathFor(parse(contentRef));
    }

    private Path pathFor(ParsedReference reference) {
        Path result = root.resolve(reference.organizationSegment())
                .resolve(reference.memorySegment()).resolve(reference.digestHex()).normalize();
        if (!result.startsWith(root) || result.startsWith(tombstoneRoot)) {
            throw new IllegalArgumentException("memory content reference escaped provider root");
        }
        return result;
    }

    private static ParsedReference parse(String contentRef) {
        String value = Objects.requireNonNull(contentRef, "memory content reference must not be null");
        if (!value.startsWith(PREFIX)) throw new IllegalArgumentException("unsupported memory content reference");
        String[] parts = value.substring(PREFIX.length()).split("/", -1);
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank()
                || !parts[2].matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("invalid memory content reference");
        }
        decodeId(parts[0]);
        decodeId(parts[1]);
        return new ParsedReference(parts[0], parts[1], parts[2], "sha256:" + parts[2]);
    }

    private static void validateExternalReference(String contentRef) {
        String value = Objects.requireNonNull(contentRef,
                "memory content reference must not be null");
        if (value.isBlank() || !value.equals(value.trim()) || value.length() > 512) {
            throw new IllegalArgumentException("invalid external memory content reference");
        }
        // Do not turn arbitrary text into a provider claim.  External body
        // references must be URI-like and are intentionally not dereferenced
        // by the local filesystem provider.
        if (!value.matches("[A-Za-z][A-Za-z0-9+.-]*://.+")) {
            throw new IllegalArgumentException("unsupported external memory content reference");
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeId(String value) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            new StableId(decoded);
            return decoded;
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("invalid encoded memory identifier", failure);
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static void verify(Path path, String expected) throws IOException {
        verify(Files.readAllBytes(path), expected);
    }

    private static void verify(byte[] bytes, String expected) {
        if (!digest(bytes).equals(expected)) {
            throw new IllegalStateException("memory content digest mismatch");
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record ParsedReference(String organizationSegment, String memorySegment,
                                   String digestHex, String digest) {
    }
}
