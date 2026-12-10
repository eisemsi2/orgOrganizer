package com.orgask.orchestration;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Minimal JSON writing for jsonb columns (flat string maps), so this module needs no JSON library. */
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
