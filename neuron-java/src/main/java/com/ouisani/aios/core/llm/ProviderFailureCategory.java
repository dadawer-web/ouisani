package com.ouisani.aios.core.llm;

import java.util.Locale;

/** Stable, provider-neutral classification for an inference failure. */
public enum ProviderFailureCategory {
    RATE_LIMITED,
    QUOTA_EXHAUSTED,
    AUTH_FAILED,
    TRANSIENT,
    PERMANENT;

    /** Only provider capacity failures open the global provider circuit. */
    public boolean opensCircuit() {
        return this == RATE_LIMITED || this == QUOTA_EXHAUSTED;
    }

    /**
     * Classifies an HTTP response without retaining the response body.  The
     * body is accepted only as a short-lived discriminator because providers
     * sometimes put {@code insufficient_quota} in a JSON error code.
     */
    public static ProviderFailureCategory fromHttp(int statusCode,
                                                    String providerCode,
                                                    String responseBody) {
        String signal = ((providerCode == null ? "" : providerCode) + " "
                + (responseBody == null ? "" : responseBody)).toLowerCase(Locale.ROOT);
        // Providers occasionally return quota/billing exhaustion with a
        // status other than 429.  It is still a capacity failure and must
        // open the same provider/account/model circuit.  Authentication
        // statuses take precedence so an auth response cannot be mistaken
        // for a quota response merely because its body contains a generic
        // billing word.
        if (statusCode != 401 && statusCode != 403
                && (signal.contains("quota") || signal.contains("billing")
                || signal.contains("insufficient_quota")
                || signal.contains("insufficient quota"))) {
            return QUOTA_EXHAUSTED;
        }
        if (statusCode == 429) {
            return signal.contains("quota") || signal.contains("billing")
                    || signal.contains("insufficient")
                    ? QUOTA_EXHAUSTED : RATE_LIMITED;
        }
        if (statusCode == 401 || statusCode == 403) return AUTH_FAILED;
        if (statusCode == 408 || statusCode == 425 || statusCode == 500
                || statusCode == 502 || statusCode == 503 || statusCode == 504) {
            return TRANSIENT;
        }
        return PERMANENT;
    }
}
