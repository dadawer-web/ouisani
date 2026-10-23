package com.ouisani.aios.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * P0-03 static guard: authentication must not regress to URL credentials or
 * allow-all CORS in the application source.  target/vendor are deliberately
 * outside the scan roots.
 */
class P003AuthBoundaryArchitectureTest {

    @Test
    void backendDoesNotReadTokenFromQueryOrExposeWildcardCors() throws IOException {
        Path root = Path.of("src/main/java");
        String source = readJavaSources(root);

        assertFalse(source.contains("queryParam(\"token\")"));
        assertFalse(source.contains("extractFromQuery"));
        assertFalse(source.contains("Access-Control-Allow-Origin\", \"*\""));
        assertFalse(source.contains("Access-Control-Allow-Origin\",\"*\""));
        assertFalse(source.contains("anyHost()"));
    }

    @Test
    void frontendDoesNotContainFixedSecretOrUrlToken() throws IOException {
        Path root = Path.of("..", "neuron-workflow-ui", "src");
        String source = readSources(root, ".ts", ".tsx");

        assertFalse(source.contains("AIOS-SUPER-SECRET-KEY"));
        assertFalse(source.contains("?token="));
        assertFalse(source.contains("&token="));
    }

    private static String readJavaSources(Path root) throws IOException {
        return readSources(root, ".java");
    }

    private static String readSources(Path root, String... suffixes) throws IOException {
        if (!Files.isDirectory(root)) return "";
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> hasSuffix(path, suffixes))
                    .map(P003AuthBoundaryArchitectureTest::read)
                    .reduce("", String::concat);
        }
    }

    private static boolean hasSuffix(Path path, String[] suffixes) {
        String name = path.getFileName().toString();
        for (String suffix : suffixes) {
            if (name.endsWith(suffix)) return true;
        }
        return false;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException error) {
            throw new IllegalStateException("Unable to read architecture source: " + path, error);
        }
    }
}
