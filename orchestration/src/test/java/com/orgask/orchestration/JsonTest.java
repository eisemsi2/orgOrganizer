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
}
