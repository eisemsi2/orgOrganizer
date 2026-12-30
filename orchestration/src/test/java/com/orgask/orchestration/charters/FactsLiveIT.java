package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.orchestration.charters.Facts.Told;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0031 with a real model. Opt-in like {@code LlmLiveIT}, less than a cent: runs when {@code ORGASK_LIVE_LLM=true} and
 * {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise.
 */
@Timeout(120)
class FactsLiveIT {

    @Test
    void shortAnswersAreEnoughWithTheirQuestion() {
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        String model = System.getenv().getOrDefault("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1");
        String url = System.getenv().getOrDefault("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1");
        Position hygiene = new Position("Hygiene", new Charter("how to clean things", Optional.empty(), Optional.empty()),
                BindingKind.AGENT, false, List.of());
        Position top = new Position("Director", new Charter("press", Optional.empty(), Optional.empty()), BindingKind.HUMAN, true, List.of(hygiene));
        Told useless = new Told("Hygiene", "Where are the cleaning supplies?", "it depends");
        Facts.Added added;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(url, new ApiKey(key)), Duration.ofMinutes(1), 4)) {
            added = new Facts(client, model, top).add(List.of(new Told("Hygiene", "Do I have to wear gloves while cleaning?", "Only in the lab"),
                    useless, new Told("Hygiene", "Womit putze ich die Liegen?", "mit dem blauen Spray")), LocalDate.of(2026, 12, 30), System.out::println);
        }
        System.out.println(FactsText.of(added, model));

        assertThat(added.checked()).isEqualTo(3);
        assertThat(added.without()).containsExactly(useless);
    }
}
