package com.ouisani.aios.core.persistence.sqlite;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Immutable, checksummed database migration definition. */
public record SqliteMigration(int version, String name, List<String> statements) {

    public SqliteMigration {
        if (version <= 0) throw new IllegalArgumentException("migration version must be positive");
        name = requireName(name);
        if (statements == null || statements.isEmpty()) {
            throw new IllegalArgumentException("migration statements must not be empty");
        }
        statements = statements.stream()
                .map(statement -> Objects.requireNonNull(statement, "migration SQL must not be null"))
                .map(String::trim)
                .peek(statement -> {
                    if (statement.isBlank()) {
                        throw new IllegalArgumentException("migration SQL must not be blank");
                    }
                })
                .toList();
    }

    public String checksum() {
        String canonical = version + "\n" + name + "\n" + String.join("\n", statements);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String requireName(String value) {
        String name = Objects.requireNonNull(value, "migration name must not be null").trim();
        if (name.isBlank() || !name.matches("[a-z0-9_]+")) {
            throw new IllegalArgumentException("migration name must be lowercase snake_case");
        }
        return name;
    }
}
