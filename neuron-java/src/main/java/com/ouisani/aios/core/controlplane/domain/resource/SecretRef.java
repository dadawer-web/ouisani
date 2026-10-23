package com.ouisani.aios.core.controlplane.domain.resource;

import java.util.Objects;

/** A reference key, never the credential value itself. */
public record SecretRef(String key) {
    public SecretRef {
        key = Objects.requireNonNull(key, "secret reference key must not be null");
        if (key.isBlank() || !key.equals(key.trim())) {
            throw new IllegalArgumentException("secret reference key must not be blank or padded");
        }
    }
}
