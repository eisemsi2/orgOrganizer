package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0028, ADR-0029 and ADR-0037 with a real model: planted problems, a change that helps, and an edit that lost a fact. Opt-in like {@code LlmLiveIT}, about
 * 25 cents: runs when {@code ORGASK_LIVE_LLM=true} and {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise.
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
    void findsWhatWasPlantedAndSuggestsAChangeThatHelpsAndNoticesWhatAnEditLost() {
        String model = System.getenv().getOrDefault("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1");
        String url = System.getenv().getOrDefault("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1");
        List<Review> reviews = new ArrayList<>();
        List<Edits> edits = new ArrayList<>();
        Suggestions suggestions;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(url, new ApiKey(key)),
                Duration.ofMinutes(2), 4)) {
            CharterReview review = new CharterReview(client, model, founder(), 4, 8);
            Charter billing = new Charter("invoices, payment problems, refunds, discounts", Optional.empty(), Optional.of("Invoices are due after 30 days. "
                    + "Customers can return a machine within 30 days. After five orders, customers get a discount of 12%."));
            Step step = review.suggest(Map.of("Billing", billing), System.out::println, reviews::add, edits::add);
            if (step instanceof Undecided open) {
                for (int i = 0; i < open.decisions().size(); i++) {
                    System.out.println(DecisionText.of(open.decisions().get(i), i + 1, open.decisions().size()) + "\n");
                }
                assertThat(open.decisions()).as("both charters name refunds, so somebody has to decide").anyMatch(decision -> decision.candidates()
                        .stream().filter(one -> List.of("Billing", "Support").contains(one.title())).allMatch(one -> one.words().contains("refunds")));
                suggestions = review.suggest(open, open.decisions().stream().map(decision -> decision.candidates().stream()
                        .map(Undecided.Candidate::title).filter("Billing"::equals).findFirst().orElse("")).toList(), System.out::println);
            } else {
                suggestions = (Suggestions) step;
            }
        }
        System.out.println(ReviewText.of(reviews.getFirst(), model) + "\n\n" + EditsText.of(edits.getFirst(), 1) + "\n" + SuggestionText.of(suggestions, model));

        assertThat(edits.getFirst().comparison().verdict()).as("Billing no longer knows the discount").isEqualTo(Verdict.WORSE);
        assertThat(reviews.getFirst().findings())
                .anyMatch(found -> found instanceof Finding.Overlap overlap && overlap.titles().containsAll(List.of("Billing", "Support")))
                .anyMatch(found -> found instanceof Finding.Unnamed unnamed && unnamed.title().equals("Head of Product"))
                .contains(new Finding.TooThin("Special projects"))
                .anyMatch(found -> found instanceof Finding.DifferentFacts facts && (facts.quoteOne() + facts.quoteOther())
                        .matches(".*(14.*30|30.*14).*"))
                .anyMatch(found -> found instanceof Finding.AgentCannotAnswer agent && agent.title().equals("App"));
        assertThat(suggestions.tried()).as("Head of Product has to name the outages, or they never get to App")
                .anyMatch(tried -> tried.suggestion().owner().equals("App") && tried.comparison().verdict() == Verdict.BETTER);
    }

    private static Position founder() {
        Position support = position("Support", BindingKind.HUMAN, "customer questions, returns, refunds, broken machines",
                "Customers can return a machine within 14 days.");
        Position billing = position("Billing", BindingKind.AGENT, "invoices, payment problems, refunds, discounts",
                "Invoices are due after 30 days. Customers can return a machine within 30 days.");
        Position app = position("App", BindingKind.AGENT, "the mobile app, app releases, outages of the cloud service", null);
        Position projects = position("Special projects", BindingKind.HUMAN, "Owns several topics.", null);
        return position("Founder", BindingKind.HUMAN, "strategy, funding", null,
                position("Head of Customers", BindingKind.HUMAN, "customers, their orders, complaints and payments", null, support, billing),
                position("Head of Product", BindingKind.HUMAN, "the roadmap, coffee machines, new features", null, app, projects));
    }

    private static Position position(String title, BindingKind answeredBy, String answers, String knows, Position... reports) {
        return new Position(title, new Charter(answers, Optional.empty(), Optional.ofNullable(knows)), answeredBy, true, List.of(reports));
    }
}
