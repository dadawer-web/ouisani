package com.ouisani.aios.sdk.v1.transport;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JSON codec for the standalone SDK; it has no application dependency. */
final class JsonCodec {
    private JsonCodec() {
    }

    static String write(Object value) {
        StringBuilder output = new StringBuilder();
        write(value, output, false);
        return output.toString();
    }

    static String canonical(Object value) {
        StringBuilder output = new StringBuilder();
        write(value, output, true);
        return output.toString();
    }

    static Object parse(String value) {
        if (value == null) throw new IllegalArgumentException("JSON must not be null");
        Parser parser = new Parser(value);
        Object result = parser.value();
        parser.skipWhitespace();
        if (!parser.atEnd()) throw new IllegalArgumentException("trailing JSON content");
        return result;
    }

    private static void write(Object value, StringBuilder output, boolean sortKeys) {
        if (value == null) {
            output.append("null");
        } else if (value instanceof String text) {
            writeString(text, output);
        } else if (value instanceof Character character) {
            writeString(character.toString(), output);
        } else if (value instanceof Boolean || value instanceof Number) {
            if (value instanceof Double number && (!Double.isFinite(number))) {
                throw new IllegalArgumentException("JSON number must be finite");
            }
            if (value instanceof Float number && (!Float.isFinite(number))) {
                throw new IllegalArgumentException("JSON number must be finite");
            }
            output.append(value);
        } else if (value instanceof Map<?, ?> map) {
            output.append('{');
            List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
            if (sortKeys) entries.sort(Comparator.comparing(entry -> String.valueOf(entry.getKey())));
            for (int index = 0; index < entries.size(); index++) {
                if (index > 0) output.append(',');
                Map.Entry<?, ?> entry = entries.get(index);
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("JSON object keys must be strings");
                }
                writeString(key, output);
                output.append(':');
                write(entry.getValue(), output, sortKeys);
            }
            output.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            output.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) output.append(',');
                write(item, output, sortKeys);
                first = false;
            }
            output.append(']');
        } else if (value.getClass().isArray()) {
            output.append('[');
            for (int index = 0; index < Array.getLength(value); index++) {
                if (index > 0) output.append(',');
                write(Array.get(value, index), output, sortKeys);
            }
            output.append(']');
        } else {
            throw new IllegalArgumentException("unsupported JSON value: " + value.getClass().getName());
        }
    }

    private static void writeString(String value, StringBuilder output) {
        output.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> output.append("\\\"");
                case '\\' -> output.append("\\\\");
                case '\b' -> output.append("\\b");
                case '\f' -> output.append("\\f");
                case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r");
                case '\t' -> output.append("\\t");
                default -> {
                    if (character < 0x20) {
                        output.append(String.format("\\u%04x", (int) character));
                    } else {
                        output.append(character);
                    }
                }
            }
        }
        output.append('"');
    }

    private static final class Parser {
        private final String input;
        private int position;

        private Parser(String input) {
            this.input = input;
        }

        private Object value() {
            skipWhitespace();
            if (atEnd()) throw error("missing JSON value");
            return switch (input.charAt(position)) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private Map<String, Object> object() {
            expect('{');
            Map<String, Object> result = new LinkedHashMap<>();
            skipWhitespace();
            if (take('}')) return result;
            while (true) {
                skipWhitespace();
                if (atEnd() || input.charAt(position) != '"') throw error("object key must be a string");
                String key = string();
                skipWhitespace();
                expect(':');
                result.put(key, value());
                skipWhitespace();
                if (take('}')) return result;
                expect(',');
            }
        }

        private List<Object> array() {
            expect('[');
            List<Object> result = new ArrayList<>();
            skipWhitespace();
            if (take(']')) return result;
            while (true) {
                result.add(value());
                skipWhitespace();
                if (take(']')) return result;
                expect(',');
            }
        }

        private String string() {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (!atEnd()) {
                char character = input.charAt(position++);
                if (character == '"') return result.toString();
                if (character != '\\') {
                    if (character < 0x20) throw error("control character in JSON string");
                    result.append(character);
                    continue;
                }
                if (atEnd()) throw error("unfinished JSON escape");
                char escape = input.charAt(position++);
                switch (escape) {
                    case '"', '\\', '/' -> result.append(escape);
                    case 'b' -> result.append('\b');
                    case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case 'u' -> result.append(unicodeEscape());
                    default -> throw error("invalid JSON escape");
                }
            }
            throw error("unterminated JSON string");
        }

        private char unicodeEscape() {
            if (position + 4 > input.length()) throw error("short unicode escape");
            String digits = input.substring(position, position + 4);
            position += 4;
            try {
                return (char) Integer.parseInt(digits, 16);
            } catch (NumberFormatException error) {
                throw error("invalid unicode escape");
            }
        }

        private Object number() {
            int start = position;
            if (take('-')) {
                // sign consumed
            }
            digits();
            boolean decimal = take('.');
            if (decimal) digits();
            if (take('e') || take('E')) {
                decimal = true;
                take('+');
                take('-');
                digits();
            }
            String token = input.substring(start, position);
            try {
                return decimal ? Double.parseDouble(token) : Long.parseLong(token);
            } catch (NumberFormatException error) {
                throw error("invalid JSON number");
            }
        }

        private void digits() {
            int start = position;
            while (!atEnd() && Character.isDigit(input.charAt(position))) position++;
            if (start == position) throw error("JSON number needs digits");
        }

        private Object literal(String expected, Object value) {
            if (!input.regionMatches(position, expected, 0, expected.length())) {
                throw error("invalid JSON literal");
            }
            position += expected.length();
            return value;
        }

        private void expect(char expected) {
            if (atEnd() || input.charAt(position) != expected) throw error("expected '" + expected + "'");
            position++;
        }

        private boolean take(char expected) {
            if (!atEnd() && input.charAt(position) == expected) {
                position++;
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (!atEnd() && Character.isWhitespace(input.charAt(position))) position++;
        }

        private boolean atEnd() {
            return position >= input.length();
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at offset " + position);
        }
    }
}
