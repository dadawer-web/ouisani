package com.ouisani.aios.core.llm;

import java.util.Objects;

/**
 * Durable circuit scope.  {@code accountRef} is a non-secret reference or
 * fingerprint, never the provider credential itself.
 */
public record ProviderCircuitKey(String provider, String accountRef, String model) {

    public ProviderCircuitKey {
        provider = component(provider, "provider");
        accountRef = component(accountRef, "accountRef");
        model = component(model, "model");
    }

    public String stableValue() {
        return provider + "/" + accountRef + "/" + model;
    }

    @Override
    public String toString() {
        return stableValue();
    }

    private static String component(String value, String field) {
        String result = Objects.requireNonNull(value, field + " must not be null").trim();
        if (result.isBlank() || !result.equals(value) || result.length() > 128
                || !result.matches("[A-Za-z0-9][A-Za-z0-9._:@/-]*")) {
            throw new IllegalArgumentException(field + " is not a safe circuit key component");
        }
        return result;
    }
}
