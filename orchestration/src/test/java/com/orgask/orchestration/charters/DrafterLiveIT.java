package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0030 with a real model. Opt-in like {@code LlmLiveIT}, less than a cent: runs when {@code ORGASK_LIVE_LLM=true} and
 * {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise.
 */
@Timeout(120)
class DrafterLiveIT {

    @Test
    void realLinesAreSortedIntoParts() {
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        String model = System.getenv().getOrDefault("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1");
        String url = System.getenv().getOrDefault("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1");
        Position top = position("Director", position("Head nurse", position("Shifts"), position("Hygiene")), position("Office"));
        Draft draft;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(url, new ApiKey(key)), Duration.ofMinutes(1), 4)) {
            draft = new Drafter(client, model, top).draft(Map.of("Director", "press", "Head nurse", "",
                    "Shifts", "who works when, calling in sick. I don't do holidays, that's the office",
                    "Hygiene", "how to clean things. After a needle injury go to the emergency room within one hour",
                    "Office", "Urlaub, Gehalt, aber keine Dienstpläne"), LocalDate.of(2026, 12, 30), System.out::println);
        }
        System.out.println(DraftText.of(draft, model));

        assertThat(draft.asSaid()).isEmpty();
        assertThat(draft.without()).isEmpty();
        assertThat(draft.charters().get("Shifts")).isEqualTo(new Charter("who works when, calling in sick", Optional.of("holidays (Office)"),
                Optional.empty()));
        assertThat(draft.charters().get("Hygiene").knows()).hasValueSatisfying(facts -> assertThat(facts)
                .startsWith("As of 30 December 2026:\n").contains("within one hour"));
        assertThat(draft.charters().get("Head nurse").answers()).contains("who works when (Shifts)").contains("(Hygiene)");
        assertThat(draft.charters().get("Office").leavesToOthers()).hasValueSatisfying(left -> assertThat(left).startsWith("Dienstpläne"));
    }

    private static Position position(String title, Position... reports) {
        return new Position(title, new Charter("", Optional.empty(), Optional.empty()), BindingKind.HUMAN, true, List.of(reports));
    }
}
