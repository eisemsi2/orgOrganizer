package com.orgask.app;

import com.orgask.orchestration.charters.Undecided;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * A review as one word, for the way from {@code charters suggest} to the same command with a person's decisions: in between
 * they think, and the container is gone. It isn't a secret and proves nothing. Going on checks every position again.
 */
final class UndecidedCode {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private UndecidedCode() {}

    static String of(Undecided open) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsString(open).getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException if it isn't one of these codes */
    static Undecided read(String code) {
        try {
            Undecided open = JSON.readValue(new String(Base64.getUrlDecoder().decode(code), StandardCharsets.UTF_8), Undecided.class);
            if (open == null || open.decisions() == null || open.others() == null || open.questions() == null || open.used() == null) {
                throw new IllegalArgumentException("not a code");
            }
            return open;
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not a code", e);
        }
    }
}
