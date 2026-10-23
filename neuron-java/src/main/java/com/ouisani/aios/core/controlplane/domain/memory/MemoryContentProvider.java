package com.ouisani.aios.core.controlplane.domain.memory;

/**
 * Body storage boundary.  Implementations own bytes and secrets; the
 * governance layer stores only the returned/reference value.
 */
public interface MemoryContentProvider {

    String providerName();

    /** Validate/retain an already-created content reference. */
    void retain(String contentRef);

    /**
     * Safe diagnostic for metadata-only references.  A provider may accept a
     * reference owned by another connector while still making it explicit
     * that this process cannot verify the body.
     */
    default String verificationStatus(String contentRef) {
        return "VERIFIED_BY_PROVIDER";
    }

    /** Tombstone the referenced body; failure must be surfaced to governance. */
    void tombstone(String contentRef);
}
