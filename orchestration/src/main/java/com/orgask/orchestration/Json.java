package com.orgask.orchestration;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Minimal JSON writing for jsonb columns, so this module needs no JSON library. */
public final class Json {

    private Json() {}

    public static String objects(List<Map<String, String>> objects) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < objects.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(object(objects.get(i)));
        }
        return out.append(']').toString();
    }

    public static String object(Map<String, String> fields) {
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> field : new TreeMap<>(fields).entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            string(out, field.getKey()).append(':');
            if (field.getValue() == null) {
                out.append("null");
            } else {
                string(out, field.getValue());
            }
        }
        return out.append('}').toString();
    }

    /**
     * Any value a JSON parser returns: maps with string keys (written with sorted keys), lists, strings, numbers,
     * booleans and null. Used for tool call arguments (ADR-0025), which may nest.
     *
     * @throws IllegalArgumentException for anything else, or a non-finite number
     */
    public static String value(Object value) {
        return write(new StringBuilder(), value).toString();
    }

    private static StringBuilder write(StringBuilder out, Object value) {
        switch (value) {
            case null -> out.append("null");
            case String text -> string(out, text);
            case Boolean bool -> out.append(bool);
            case Double d when !Double.isFinite(d) -> throw new IllegalArgumentException("not a JSON number: " + d);
            case Float f when !Float.isFinite(f) -> throw new IllegalArgumentException("not a JSON number: " + f);
            case Number number -> out.append(number);
            case Map<?, ?> map -> {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("JSON object keys are strings");
                    }
                    sorted.put(key, entry.getValue());
                }
                out.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    write(string(out, entry.getKey()).append(':'), entry.getValue());
                }
                out.append('}');
            }
            case List<?> list -> {
                out.append('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(out, list.get(i));
                }
                out.append(']');
            }
            default -> throw new IllegalArgumentException("not a JSON value: " + value.getClass().getSimpleName());
        }
        return out;
    }

    private static StringBuilder string(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u%04x".formatted((int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"');
    }
}
