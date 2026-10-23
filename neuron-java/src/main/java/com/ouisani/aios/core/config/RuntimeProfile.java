package com.ouisani.aios.core.config;

import java.util.Locale;

/**
 * 最小运行时 profile。
 *
 * <p>Profile 只描述启动边界和默认安全策略，不负责装配业务模块。
 * 默认 profile 为 local，实验模块必须显式选择 experimental profile。</p>
 */
public enum RuntimeProfile {
    LOCAL("local"),
    TEST("test"),
    TEAM("team"),
    EXPERIMENTAL("experimental");

    private final String value;

    RuntimeProfile(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static RuntimeProfile parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return LOCAL;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (normalized) {
            case "local", "dev", "development" -> LOCAL;
            case "test", "tests" -> TEST;
            case "team", "shared" -> TEAM;
            case "experimental", "experiment", "exp" -> EXPERIMENTAL;
            default -> throw new IllegalArgumentException(
                    "Unknown runtime profile: " + raw + ". Expected local, test, team, or experimental");
        };
    }
}
