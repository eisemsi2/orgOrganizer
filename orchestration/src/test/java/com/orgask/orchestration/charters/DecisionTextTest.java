package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class DecisionTextTest {

    @Test
    void theQuestionsThenWhoCouldAnswer() {
        Undecided.Decision decision = new Undecided.Decision(3, "refunds", List.of(new Undecided.Candidate("Support", "returns and refunds"),
                new Undecided.Candidate("Customer care", "")), List.of("App"), List.of(
                        new Problem.Line("Who approves a refund over 500 euros?", "Support", "Customer care, Support"),
                        new Problem.Line("How long does it take?", "Support", "Customer care")));

        assertThat(DecisionText.of(decision, 1, 2)).isEqualTo("""
                1 of 2. Who should answer questions about refunds?

                     "Who approves a refund over 500 euros?"
                        went to Customer care, Support
                     "How long does it take?"
                        went to Customer care

                   1  Support        its charter says "returns and refunds"
                   2  Customer care  its charter doesn't name this""");
    }
}
