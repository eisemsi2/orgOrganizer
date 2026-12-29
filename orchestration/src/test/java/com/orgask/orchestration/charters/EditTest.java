package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.Edit.Part;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EditTest {

    private static final Charter SUPPORT = new Charter("customer questions, returns, refunds, broken machines", Optional.empty(),
            Optional.of("Returns within 14 days."));

    @Test
    void takesATopicOutOfAList() {
        assertThat(answers("refunds", "")).isEqualTo("customer questions, returns, broken machines");
        assertThat(answers("refunds, ", "")).isEqualTo("customer questions, returns, broken machines");
        assertThat(answers("customer questions", "")).isEqualTo("returns, refunds, broken machines");
        assertThat(answers("broken machines", "")).isEqualTo("customer questions, returns, refunds");
    }

    @Test
    void replacesWords() {
        assertThat(answers("customer questions", "questions before an order"))
                .isEqualTo("questions before an order, returns, refunds, broken machines");
    }

    @Test
    void addsATopicAtTheEnd() {
        assertThat(answers("", "outages (App)")).isEqualTo("customer questions, returns, refunds, broken machines, outages (App)");
        assertThat(apply(new Charter("Answers for prices.", Optional.empty(), Optional.empty()), Part.ANSWERS, "", "Also discounts."))
                .map(Charter::answers).hasValue("Answers for prices. Also discounts.");
    }

    @Test
    void takesASentenceOutOfAText() {
        Charter prose = new Charter("Knows customers. Answers for refunds. Plans the week.\nWrites the report.", Optional.empty(), Optional.empty());

        assertThat(apply(prose, Part.ANSWERS, "Answers for refunds.", "")).map(Charter::answers)
                .hasValue("Knows customers. Plans the week.\nWrites the report.");
    }

    @Test
    void whatIsLeftToOthersCanStartEmptyAndBecomeEmpty() {
        Charter leaves = apply(SUPPORT, Part.LEAVES_TO_OTHERS, "", "refunds (Billing)").orElseThrow();
        assertThat(leaves.leavesToOthers()).hasValue("refunds (Billing)");
        assertThat(apply(leaves, Part.LEAVES_TO_OTHERS, "", "prices (Sales)")).map(Charter::leavesToOthers)
                .hasValue(Optional.of("refunds (Billing), prices (Sales)"));
        assertThat(apply(leaves, Part.LEAVES_TO_OTHERS, "refunds (Billing)", "")).map(Charter::leavesToOthers).hasValue(Optional.empty());
    }

    @Test
    void onlyThePartIsChanged() {
        Charter changed = apply(SUPPORT, Part.ANSWERS, "refunds", "").orElseThrow();

        assertThat(changed.knows()).isEqualTo(SUPPORT.knows());
        assertThat(changed.leavesToOthers()).isEmpty();
    }

    @Test
    void wordsHaveToBeThereExactlyOnceAndWhole() {
        assertThat(apply(SUPPORT, Part.ANSWERS, "invoices", "")).as("not there").isEmpty();
        assertThat(apply(SUPPORT, Part.ANSWERS, "refund", "")).as("half a word").isEmpty();
        assertThat(apply(SUPPORT, Part.LEAVES_TO_OTHERS, "refunds", "")).as("in the other part").isEmpty();
        assertThat(apply(new Charter("refunds, late refunds", Optional.empty(), Optional.empty()), Part.ANSWERS, "refunds", ""))
                .as("twice").isEmpty();
    }

    @Test
    void anEditThatChangesNothingOrLeavesNothingIsNone() {
        assertThat(apply(SUPPORT, Part.ANSWERS, "", "")).isEmpty();
        assertThat(apply(SUPPORT, Part.ANSWERS, "refunds", "refunds")).isEmpty();
        assertThat(apply(new Charter("refunds", Optional.empty(), Optional.empty()), Part.ANSWERS, "refunds", "")).isEmpty();
    }

    @Test
    void commasThatComeWithTheWordsAreNotDoubled() {
        assertThat(all(edit("", ", outages (App)"), edit("", "backups, "))).as("a model likes to add its own")
                .hasValue("customer questions, returns, refunds, broken machines, outages (App), backups");
        assertThat(all(edit("refunds", ", paid refunds,"))).hasValue("customer questions, returns, paid refunds, broken machines");
        assertThat(all(edit(", refunds, ", ", paid refunds, "))).as("they belong to what goes")
                .hasValue("customer questions, returns, paid refunds, broken machines");
        assertThat(all(edit("", " , "))).as("nothing but a comma is no change").isEmpty();
    }

    @Test
    void severalEditsAllReferToTheOriginalText() {
        assertThat(all(edit("refunds", ""), edit("returns", ""), edit("", "outages"), edit("", "backups")))
                .hasValue("customer questions, broken machines, outages, backups");
        assertThat(all(edit("broken machines", ""), edit("refunds", ""))).hasValue("customer questions, returns");
        assertThat(all(edit("refunds,", ""), edit("broken machines", ""))).as("the comma between them goes once")
                .hasValue("customer questions, returns");
        assertThat(all(edit("returns", "refunds after returns"), edit("refunds", "money back")))
                .as("the second means the word that was there").hasValue("customer questions, refunds after returns, money back, broken machines");
    }

    @Test
    void editsOfTheSameWordsDoNotFitTogether() {
        assertThat(all(edit("refunds", "paid refunds"), edit("refunds", ""))).as("it would leave 'paid'").isEmpty();
        assertThat(all(edit("returns, refunds", "returns"), edit("refunds, broken machines", "machines"))).isEmpty();
        assertThat(all(edit("refunds", "paid refunds"), edit("refunds", "paid refunds"))).as("the same edit counts once")
                .hasValue("customer questions, returns, paid refunds, broken machines");
    }

    private static Edit edit(String remove, String add) {
        return new Edit("Support", Part.ANSWERS, remove, add);
    }

    private static Optional<String> all(Edit... edits) {
        return Edit.apply(SUPPORT, List.of(edits)).map(Charter::answers);
    }

    private static String answers(String remove, String add) {
        return apply(SUPPORT, Part.ANSWERS, remove, add).map(Charter::answers).orElse("refused");
    }

    private static Optional<Charter> apply(Charter charter, Part part, String remove, String add) {
        return Edit.apply(charter, List.of(new Edit("Support", part, remove, add)));
    }
}
