package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0028 with a real model: does the review find problems planted in the charters? Opt-in like {@code LlmLiveIT}, about
 * 3 cents: runs when {@code ORGASK_LIVE_LLM=true} and {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise.
 */
@Timeout(300)
class CharterReviewLiveIT {

    private final String key = System.getenv("MODEL_API_KEY");

    @BeforeEach
    void onlyWhenAsked() {
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
    }

    @Test
    void findsWhatWasPlanted() {
        Position support = position("Support", BindingKind.HUMAN, "customer questions, returns, refunds, broken machines\n"
                + "Knows: Customers can return a machine within 14 days.");
        Position billing = position("Billing", BindingKind.AGENT, "invoices, payment problems, refunds, discounts\n"
                + "Knows: Invoices are due after 30 days. Customers can return a machine within 30 days.");
        Position app = position("App", BindingKind.AGENT, "the mobile app, app releases, outages of the cloud service");
        Position projects = position("Special projects", BindingKind.HUMAN, "Owns several topics.");
        Position founder = position("Founder", BindingKind.HUMAN, "strategy, funding",
                position("Head of Customers", BindingKind.HUMAN, "customers, their orders, complaints and payments", support, billing),
                position("Head of Product", BindingKind.HUMAN, "the roadmap, coffee machines, new features", app, projects));

        String model = System.getenv().getOrDefault("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1");
        String url = System.getenv().getOrDefault("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1");
        Review review;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(url, new ApiKey(key)),
                Duration.ofMinutes(2), 4)) {
            review = new CharterReview(client, model, founder, 4, 8).run(System.out::println);
        }

        System.out.println(ReviewText.of(review, model));
        assertThat(review.findings())
                .anyMatch(found -> found instanceof Finding.Overlap overlap && overlap.titles().containsAll(List.of("Billing", "Support")))
                .anyMatch(found -> found instanceof Finding.Unnamed unnamed && unnamed.title().equals("Head of Product"))
                .contains(new Finding.TooThin("Special projects"))
                .anyMatch(found -> found instanceof Finding.DifferentFacts facts && (facts.quoteOne() + facts.quoteOther())
                        .matches(".*(14.*30|30.*14).*"))
                .anyMatch(found -> found instanceof Finding.AgentCannotAnswer agent && agent.title().equals("App"));
    }

    private static Position position(String title, BindingKind answeredBy, String answers, Position... reports) {
        return new Position(title, charter(answers), answeredBy, true, List.of(reports));
    }

    private static Charter charter(String answers) {
        return new Charter(answers, Optional.empty(), Optional.empty());
    }
}
