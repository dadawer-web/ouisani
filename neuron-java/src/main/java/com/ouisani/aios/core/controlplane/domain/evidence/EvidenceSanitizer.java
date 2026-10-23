package com.ouisani.aios.core.controlplane.domain.evidence;

import java.util.Objects;
import java.util.regex.Pattern;

/** Small, deterministic redactor used before a summary or reference reaches persistence. */
public final class EvidenceSanitizer {

    private static final String REDACTED = "[REDACTED]";
    private static final Pattern FIXED_SECRET = Pattern.compile(
            "(?i)AIOS-SUPER-SECRET-KEY|(?:sk|key)-[A-Za-z0-9_-]{16,}");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)(\\b(?:authorization\\s*:\\s*bearer|bearer)\\s+)[^\\s,;]+");
    private static final Pattern QUERY_SECRET = Pattern.compile(
            "(?i)([?&](?:token|secret|api[_-]?key|password)=)[^&\\s]+");
    private static final Pattern ASSIGNMENT_SECRET = Pattern.compile(
            "(?i)(\\b(?:token|secret|password|api[_-]?key)\\s*[:=]\\s*)[^\\s,;]+");

    private EvidenceSanitizer() {
    }

    /** Redacts values, while retaining enough stable context for an audit summary. */
    public static String redact(String value) {
        Objects.requireNonNull(value, "evidence text must not be null");
        String result = FIXED_SECRET.matcher(value).replaceAll(REDACTED);
        result = BEARER.matcher(result).replaceAll("$1" + REDACTED);
        result = QUERY_SECRET.matcher(result).replaceAll("$1" + REDACTED);
        return ASSIGNMENT_SECRET.matcher(result).replaceAll("$1" + REDACTED);
    }

    /** Location references are identifiers, not credential-bearing URLs. */
    public static String requireSafeLocation(String value) {
        String result = Objects.requireNonNull(value, "location reference must not be null");
        if (result.isBlank() || !result.equals(result.trim())) {
            throw new IllegalArgumentException("location reference must not be blank or padded");
        }
        String redacted = redact(result);
        if (!redacted.equals(result)) {
            throw new IllegalArgumentException("location reference must not contain a secret");
        }
        if (result.length() > 2048) {
            throw new IllegalArgumentException("location reference is too long");
        }
        return result;
    }
}
