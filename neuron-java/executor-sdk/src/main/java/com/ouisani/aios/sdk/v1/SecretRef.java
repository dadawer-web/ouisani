package com.ouisani.aios.sdk.v1;

/**
 * A name for a credential resolved by the host process.
 *
 * <p>The value is deliberately not the credential itself.  SDK transports
 * resolve it only when constructing an authorization header.</p>
 */
public record SecretRef(String name) {
    public SecretRef {
        name = java.util.Objects.requireNonNull(name, "secret reference name must not be null");
        if (name.isBlank() || !name.equals(name.trim()) || name.length() > 128) {
            throw new IllegalArgumentException("secret reference name is invalid");
        }
        // Keep the reference a stable, non-path value.  Secret material never
        // belongs in a public DTO or in a request URL.
        new StableId(name);
    }
}
