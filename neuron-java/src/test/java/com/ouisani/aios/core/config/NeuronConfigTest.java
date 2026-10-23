package com.ouisani.aios.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeuronConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void currentProcessConfigurationUsesSafeRootAndPassesStartupValidation() {
        NeuronConfig config = NeuronConfig.load(new String[0]);
        String diagnostics = StartupValidator.diagnostics(config);

        assertTrue(StartupValidator.inspect(config).valid(), diagnostics);
        assertFalse(config.dataRoot().equals(config.workingDirectory()));
        assertFalse(diagnostics.contains("AIOS-SUPER-SECRET-KEY"));
    }

    @Test
    void defaultLocalProfileUsesSafeDataRootAndNoExperimentalModules() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("work"));

        NeuronConfig config = NeuronConfig.fromSources(
                Map.of(), Map.of(), Map.of(), userHome, workingDirectory, 21);

        assertEquals(RuntimeProfile.LOCAL, config.profile());
        assertEquals(userHome.resolve(".aios").toAbsolutePath().normalize(), config.dataRoot());
        assertFalse(config.dataRoot().equals(workingDirectory));
        assertTrue(config.experimentalModules().isEmpty());
        assertTrue(StartupValidator.inspect(config).valid());
        assertEquals(NeuronConfig.ConfigSource.SAFE_DEFAULT, config.sourceOf("dataRoot"));
    }

    @Test
    void sourcePriorityIsCommandLineThenEnvironmentThenFileThenDefault() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("work"));
        Map<String, String> file = Map.of("port", "7001");
        Map<String, String> environment = Map.of("AIOS_HTTP_PORT", "7002");
        Map<String, String> commandLine = Map.of("port", "7003");

        NeuronConfig commandLineConfig = NeuronConfig.fromSources(
                commandLine, environment, file, userHome, workingDirectory, 21);
        assertEquals(7003, commandLineConfig.port());
        assertEquals(NeuronConfig.ConfigSource.COMMAND_LINE, commandLineConfig.sourceOf("port"));

        NeuronConfig environmentConfig = NeuronConfig.fromSources(
                Map.of(), environment, file, userHome, workingDirectory, 21);
        assertEquals(7002, environmentConfig.port());
        assertEquals(NeuronConfig.ConfigSource.ENVIRONMENT, environmentConfig.sourceOf("port"));

        NeuronConfig fileConfig = NeuronConfig.fromSources(
                Map.of(), Map.of(), file, userHome, workingDirectory, 21);
        assertEquals(7001, fileConfig.port());
        assertEquals(NeuronConfig.ConfigSource.CONFIG_FILE, fileConfig.sourceOf("port"));

        NeuronConfig defaultConfig = NeuronConfig.fromSources(
                Map.of(), Map.of(), Map.of(), userHome, workingDirectory, 21);
        assertEquals(8080, defaultConfig.port());
        assertEquals(NeuronConfig.ConfigSource.SAFE_DEFAULT, defaultConfig.sourceOf("port"));
    }

    @Test
    void heartbeatWindowUsesTheSameSourcePriorityAsTheOtherRuntimeSettings() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("heartbeat-home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("heartbeat-work"));

        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("heartbeat-suspect-after-seconds", "7"),
                Map.of("AIOS_HEARTBEAT_SUSPECT_AFTER_SECONDS", "8",
                        "AIOS_HEARTBEAT_OFFLINE_AFTER_SECONDS", "40"),
                Map.of("heartbeat-suspect-after-seconds", "9",
                        "heartbeat-offline-after-seconds", "50"),
                userHome, workingDirectory, 21);

        assertEquals(7, config.heartbeatSuspectAfterSeconds());
        assertEquals(40, config.heartbeatOfflineAfterSeconds());
        assertEquals(NeuronConfig.ConfigSource.COMMAND_LINE,
                config.sourceOf("heartbeatSuspectAfterSeconds"));
        assertEquals(NeuronConfig.ConfigSource.ENVIRONMENT,
                config.sourceOf("heartbeatOfflineAfterSeconds"));
        assertEquals(java.time.Duration.ofSeconds(7),
                config.heartbeatWindow().suspectAfter());
        assertEquals(java.time.Duration.ofSeconds(40),
                config.heartbeatWindow().offlineAfter());
    }

    @Test
    void invalidHeartbeatWindowFailsBeforeStartup() throws Exception {
        NeuronConfig config = config(Map.of(
                "AIOS_HEARTBEAT_SUSPECT_AFTER_SECONDS", "90",
                "AIOS_HEARTBEAT_OFFLINE_AFTER_SECONDS", "30"));

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream()
                .anyMatch(issue -> issue.contains("heartbeat offline window must be greater")));
    }

    @Test
    void explicitConfigFileIsLoadedWithoutPrintingItsContents() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("work"));
        Path configFile = tempDir.resolve("config.properties");
        Files.writeString(configFile, """
                profile=test
                port=3456
                bind-address=127.0.0.1
                """);

        NeuronConfig config = NeuronConfig.load(new String[]{"--config=" + configFile});

        assertEquals(RuntimeProfile.TEST, config.profile());
        assertEquals(3456, config.port());
        assertEquals(NeuronConfig.ConfigSource.CONFIG_FILE, config.sourceOf("port"));
        assertTrue(StartupValidator.diagnostics(config).contains("configFile="));
        assertFalse(StartupValidator.diagnostics(config).contains("profile=test\n"));
        assertTrue(userHome.toFile().exists());
        assertTrue(workingDirectory.toFile().exists());
    }

    @Test
    void sourceCheckoutDotEnvIsNotAnImplicitStartupDependency() throws Exception {
        Path workingDirectory = Files.createDirectories(tempDir.resolve("checkout"));
        Files.writeString(workingDirectory.resolve(".env"), "port=39991\nprofile=experimental\n");
        String previous = System.getProperty("user.dir");
        try {
            System.setProperty("user.dir", workingDirectory.toString());
            NeuronConfig config = NeuronConfig.load(new String[]{
                    "--profile=local", "--data-root=" + tempDir.resolve("data")});
            assertEquals(RuntimeProfile.LOCAL, config.profile());
            assertEquals(8080, config.port());
            assertNull(config.configFile());
        } finally {
            if (previous == null) System.clearProperty("user.dir");
            else System.setProperty("user.dir", previous);
        }
    }

    @Test
    void teamRequiresFormalIdentityAndSecret() throws Exception {
        NeuronConfig config = config(
                Map.of("AIOS_PROFILE", "team", "AIOS_AUTH_MODE", "token"));

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("formal identity")));
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("gateway Secret")));
    }

    @Test
    void remoteNoAuthIsRejected() throws Exception {
        NeuronConfig config = config(Map.of(
                "AIOS_PROFILE", "experimental",
                "AIOS_BIND_ADDRESS", "0.0.0.0",
                "AIOS_AUTH_MODE", "none"));

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("non-loopback")));
    }

    @Test
    void localNonLoopbackIsRejected() throws Exception {
        NeuronConfig config = config(Map.of("AIOS_BIND_ADDRESS", "0.0.0.0"));

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("only permits loopback")));
    }

    @Test
    void illegalPortIsRejected() throws Exception {
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of("port", "65536"), Map.of(), Map.of(),
                Files.createDirectories(tempDir.resolve("home")),
                Files.createDirectories(tempDir.resolve("work")), 21);

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("Port must be")));
    }

    @Test
    void nonDirectoryDataRootIsRejectedAsNotWritableDataDirectory() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("work"));
        Path file = Files.createFile(tempDir.resolve("not-a-directory"));
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of(), Map.of("AIOS_DATA_ROOT", file.toString()), Map.of(),
                userHome, workingDirectory, 21);

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("dataRoot is not a directory")));
    }

    @Test
    void diagnosticsRedactSecretAndIdentityAndShowSources() throws Exception {
        NeuronConfig config = config(Map.of(
                "AIOS_PROFILE", "team",
                "AIOS_AUTH_MODE", "token",
                "AIOS_GATEWAY_SECRET", "secret-value-never-print",
                "AIOS_FORMAL_IDENTITY", "identity-never-print"));

        String diagnostics = StartupValidator.diagnostics(config);

        assertTrue(StartupValidator.inspect(config).valid());
        assertFalse(diagnostics.contains("secret-value-never-print"));
        assertFalse(diagnostics.contains("identity-never-print"));
        assertTrue(diagnostics.contains("gatewaySecret=<redacted:configured>"));
        assertTrue(diagnostics.contains("formalIdentity=<redacted:configured>"));
        assertTrue(diagnostics.contains("source=ENVIRONMENT"));
    }

    @Test
    void nonJava21RuntimeIsRejected() throws Exception {
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of(), Map.of(), Map.of(),
                Files.createDirectories(tempDir.resolve("home")),
                Files.createDirectories(tempDir.resolve("work")), 17);

        StartupValidator.ValidationResult result = StartupValidator.inspect(config);

        assertFalse(result.valid());
        assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("Java feature version must be 21")));
    }

    @Test
    void experimentalModulesRequireExplicitExperimentalProfile() throws Exception {
        NeuronConfig local = config(Map.of("AIOS_EXPERIMENTAL_MODULES", "research,agi"));
        assertFalse(StartupValidator.inspect(local).valid());

        NeuronConfig experimental = config(Map.of(
                "AIOS_PROFILE", "experimental",
                "AIOS_EXPERIMENTAL_MODULES", "research"));
        assertTrue(StartupValidator.inspect(experimental).valid());
        assertEquals(java.util.Set.of("research"), experimental.experimentalModules());
    }

    @Test
    void legacyAiHomeRemainsAnExplicitCompatibilityInput() throws Exception {
        Path legacyHome = Files.createDirectories(tempDir.resolve("legacy-home"));
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of(), Map.of("AIOS_HOME", legacyHome.toString()), Map.of(),
                Files.createDirectories(tempDir.resolve("home")),
                Files.createDirectories(tempDir.resolve("work")), 21);

        assertEquals(legacyHome.toAbsolutePath().normalize(), config.dataRoot());
        assertEquals(NeuronConfig.ConfigSource.ENVIRONMENT, config.sourceOf("dataRoot"));
        assertTrue(StartupValidator.inspect(config).valid());
    }

    @Test
    void databasePathCanBeExplicitlyConfiguredAndItsSourceIsRecorded() throws Exception {
        Path userHome = Files.createDirectories(tempDir.resolve("home"));
        Path workingDirectory = Files.createDirectories(tempDir.resolve("work"));
        Path database = tempDir.resolve("database").resolve("memory.sqlite3");
        NeuronConfig config = NeuronConfig.fromSources(
                Map.of(), Map.of("AIOS_DATABASE_PATH", database.toString()), Map.of(),
                userHome, workingDirectory, 21);

        assertEquals(database.toAbsolutePath().normalize(), config.databasePath());
        assertEquals(NeuronConfig.ConfigSource.ENVIRONMENT, config.sourceOf("databasePath"));
    }

    private NeuronConfig config(Map<String, String> environment) throws Exception {
        return NeuronConfig.fromSources(
                Map.of(),
                environment,
                Map.of(),
                Files.createDirectories(tempDir.resolve("home-" + environment.hashCode())),
                Files.createDirectories(tempDir.resolve("work-" + environment.hashCode())),
                21);
    }
}
