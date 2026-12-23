package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void escapesAndSortsKeys() {
        Map<String, String> fields = new HashMap<>();
        fields.put("b", "quote \" backslash \\ newline \n tab \t bell \u0007");
        fields.put("a", null);
        assertThat(Json.object(fields))
                .isEqualTo("{\"a\":null,\"b\":\"quote \\\" backslash \\\\ newline \\n tab \\t bell \\u0007\"}");
    }

    @Test
    void writesArraysOfObjects() {
        assertThat(Json.objects(List.of(Map.of("type", "human"), Map.of()))).isEqualTo("[{\"type\":\"human\"},{}]");
        assertThat(Json.objects(List.of())).isEqualTo("[]");
    }

    @Test
    void writesAnyValueAJsonParserReturns() {
        Map<String, Object> value = new java.util.LinkedHashMap<>();
        value.put("repo", "pay\"ments");
        value.put("limit", 5);
        value.put("ratio", 0.5);
        value.put("open", true);
        value.put("labels", List.of("bug", 7));
        value.put("nested", Map.of("a", Map.of()));
        value.put("none", null);

        assertThat(Json.value(value)).isEqualTo(
                "{\"labels\":[\"bug\",7],\"limit\":5,\"nested\":{\"a\":{}},\"none\":null,\"open\":true,"
                        + "\"ratio\":0.5,\"repo\":\"pay\\\"ments\"}");
    }

    @Test
    void refusesWhatIsNotJson() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Json.value(Map.of("x", new Object())))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Json.value(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
