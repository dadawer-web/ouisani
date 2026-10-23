package com.ouisani.aios.core.controlplane.application;

import com.ouisani.aios.core.controlplane.domain.memory.MemoryContentProvider;

import java.util.Objects;

/**
 * Safe default for a deployment that has metadata but no mounted body
 * connector.  It validates references and refuses destructive body removal;
 * callers therefore cannot claim that a tombstone removed content it could
 * not reach.
 */
public final class ReferenceMemoryContentProvider implements MemoryContentProvider {

    @Override
    public String providerName() {
        return "reference-only-unmounted";
    }

    @Override
    public void retain(String contentRef) {
        String value = Objects.requireNonNull(contentRef, "memory content reference must not be null");
        if (value.isBlank() || !value.equals(value.trim())) {
            throw new IllegalArgumentException("memory content reference must not be blank or padded");
        }
        if (value.length() > 512) throw new IllegalArgumentException("memory content reference is too long");
    }

    @Override
    public String verificationStatus(String contentRef) {
        return "REFERENCE_ONLY_UNMOUNTED";
    }

    @Override
    public void tombstone(String contentRef) {
        throw new IllegalStateException("memory content connector is not mounted");
    }
}
