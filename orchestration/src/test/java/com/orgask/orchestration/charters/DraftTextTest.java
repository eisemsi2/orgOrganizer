package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.Charter;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.charters.Suggestions.Change;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DraftTextTest {

    private static final Usage USED = new Usage(2, new TokenUsage(900, 700, 0));

    @Test
    void everyChangeThenWhatIsMissing() {
        Draft draft = new Draft(List.of(
                new Change("CTO", new Charter("tech", Optional.empty(), Optional.of("We use Macs.")),
                        new Charter("tech, alerts (On-call)", Optional.empty(), Optional.of("We use Macs."))),
                new Change("On-call", new Charter("", Optional.empty(), Optional.empty()),
                        new Charter("alerts", Optional.of("prices (Sales)"), Optional.of("As of 30 December 2026:\nIt's Alice")))),
                List.of(new Draft.LeftOut("On-call", List.of("vat", "I like tea"))), List.of("Sales", "Press"), List.of("Legal", "Lab"),
                List.of(new Draft.Blocked("COO", "holidays", "Office")), USED);

        assertThat(DraftText.of(draft, "muse-ember-1.1")).isEqualTo("""
                From your words:

                     CTO, answers
                       - tech
                       + tech, alerts (On-call)
                     On-call, answers
                       + alerts
                     On-call, leaves to others
                       + prices (Sales)
                     On-call, knows
                       + As of 30 December 2026: / It's Alice

                Whoever has reports also names what those answer. Otherwise questions don't get there.

                Not in the charter:
                     On-call: "vat"
                     On-call: "I like tea"

                As you wrote it, because it couldn't be sorted into parts: Sales and Press.

                These questions won't get there. Change one of the two charters:
                     COO leaves "holidays" to others, but Office below it answers that.

                Still without a charter, because nobody said what they answer: Legal and Lab.

                Used 2 calls to muse-ember-1.1: 900 tokens in and 700 out, less than 0.1 cents.""");
    }

    @Test
    void onlyWhatThereIsToSay() {
        Draft draft = new Draft(List.of(new Change("On-call", new Charter("", Optional.empty(), Optional.empty()),
                new Charter("alerts (all of them)", Optional.empty(), Optional.empty()))), List.of(), List.of("On-call"), List.of(), List.of(),
                new Usage(1, new TokenUsage(40, 9_999, 0)));

        assertThat(DraftText.of(draft, "m")).isEqualTo("""
                From your words:

                     On-call, answers
                       + alerts (all of them)

                As you wrote it, because it couldn't be sorted into parts: On-call.

                Used 1 call to m: 100 tokens in and 10,000 out.""");
        assertThat(DraftText.of(new Draft(List.of(), List.of(), List.of(), List.of("CEO"), List.of(), new Usage(0, TokenUsage.NONE)), "m"))
                .isEqualTo("Still without a charter, because nobody said what they answer: CEO.");
    }
}
