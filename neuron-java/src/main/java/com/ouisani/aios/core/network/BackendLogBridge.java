package com.ouisani.aios.core.network;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Mirrors backend stdout/stderr (including slf4j-simple output) onto EventBus.
 * A small ring buffer lets a freshly opened frontend immediately see recent
 * backend state instead of waiting for the next workflow event.
 */
final class BackendLogBridge {
    private static final int MAX_HISTORY = 200;
    private static final int MAX_LINE_CHARS = 4_000;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean();
    private static final ConcurrentLinkedDeque<String> RECENT = new ConcurrentLinkedDeque<>();
    private static final ThreadLocal<Boolean> PUBLISHING = ThreadLocal.withInitial(() -> false);

    private BackendLogBridge() {}

    static void install() {
        if (!INSTALLED.compareAndSet(false, true)) return;
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        System.setOut(new PrintStream(new LineTeeOutputStream(originalOut, "INFO"), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new LineTeeOutputStream(originalErr, "WARN"), true, StandardCharsets.UTF_8));
        System.out.println("[BackendLogBridge] Backend log stream connected to EventBus");
    }

    static List<String> recent() {
        return new ArrayList<>(RECENT);
    }

    static String connectedSnapshot() {
        return eventJson("INFO", "Backend connected; live status log stream ready");
    }

    private static void publish(String fallbackLevel, String rawLine) {
        if (rawLine == null || rawLine.isBlank() || Boolean.TRUE.equals(PUBLISHING.get())) return;
        String line = sanitize(rawLine);
        String level = inferLevel(fallbackLevel, line);
        String event = eventJson(level, line);
        RECENT.addLast(event);
        while (RECENT.size() > MAX_HISTORY) RECENT.pollFirst();
        try {
            PUBLISHING.set(true);
            EventBus.instance().broadcast("sys.backend.logs", event);
        } finally {
            PUBLISHING.remove();
        }
    }

    private static String eventJson(String level, String line) {
        return "{\"type\":\"EVENT_BUS_LOG\",\"timestamp\":" + System.currentTimeMillis()
                + ",\"topic\":\"backend." + escape(level.toLowerCase()) + "\",\"payload\":\""
                + escape(line) + "\"}";
    }

    private static String inferLevel(String fallback, String line) {
        String upper = line.toUpperCase(java.util.Locale.ROOT);
        if (upper.contains(" ERROR ") || upper.startsWith("ERROR") || upper.contains("] ERROR")) return "ERROR";
        if (upper.contains(" WARN ") || upper.startsWith("WARN") || upper.contains("] WARN")) return "WARN";
        if (upper.contains(" INFO ") || upper.startsWith("INFO") || upper.contains("] INFO")) return "INFO";
        if (upper.contains(" DEBUG ") || upper.startsWith("DEBUG") || upper.contains("] DEBUG")) return "DEBUG";
        return fallback;
    }

    private static String sanitize(String raw) {
        String line = raw.length() <= MAX_LINE_CHARS ? raw : raw.substring(0, MAX_LINE_CHARS) + "...[truncated]";
        line = line.replaceAll("(?i)(Bearer\\s+)[A-Za-z0-9._~+\\-/=]+", "$1[REDACTED]");
        return line.replaceAll("(?i)((?:api[_-]?key|token|secret)\\s*[=:]\\s*)[^,\\s]+", "$1[REDACTED]");
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
    }

    private static final class LineTeeOutputStream extends OutputStream {
        private final PrintStream target;
        private final String fallbackLevel;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream(256);

        private LineTeeOutputStream(PrintStream target, String fallbackLevel) {
            this.target = target;
            this.fallbackLevel = fallbackLevel;
        }

        @Override
        public synchronized void write(int value) {
            target.write(value);
            capture(value);
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            target.write(bytes, offset, length);
            for (int i = offset; i < offset + length; i++) capture(bytes[i] & 0xff);
        }

        @Override
        public synchronized void flush() {
            target.flush();
        }

        private void capture(int value) {
            if (value == '\n') {
                String completed = line.toString(StandardCharsets.UTF_8).replace("\r", "");
                line.reset();
                publish(fallbackLevel, completed);
            } else {
                line.write(value);
            }
        }
    }
}
