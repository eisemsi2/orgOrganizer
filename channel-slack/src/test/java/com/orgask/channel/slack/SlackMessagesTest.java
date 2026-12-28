package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.notify.HumanTaskNotice;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.util.json.GsonFactory;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The messages of ADR-0020: what a recipient and an asker see, and that nothing in them is live markup. */
class SlackMessagesTest {

    private static final UUID REQUEST = UUID.randomUUID();
    private static final Instant DUE = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    void aQuestionShowsTheNodeQuestionAndDueTimeWithAnswerAndDeclineButtons() {
        SlackMessage message = SlackMessages.question(notice("Frontend lead", "Is the checkout UI ready?", false));

        String json = json(message.blocks());
        assertThat(json).contains("Frontend lead").contains("Is the checkout UI ready?")
                .contains("<!date^" + DUE.getEpochSecond() + "^")
                .contains("\"action_id\":\"" + SlackMessages.ANSWER_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.DECLINE_ACTION + "\"")
                .contains("\"value\":\"" + REQUEST + "\"");
        assertThat(message.text()).contains("Frontend lead").contains("Is the checkout UI ready?");
    }

    @Test
    void aReminderSaysSo() {
        assertThat(SlackMessages.question(notice("Frontend lead", "Ready?", true)).text()).containsIgnoringCase("reminder");
        assertThat(SlackMessages.question(notice("Frontend lead", "Ready?", false)).text()).doesNotContainIgnoringCase("reminder");
    }

    @Test
    void questionTextAndNodeTitlesAreEscaped() {
        SlackMessage message = SlackMessages.question(notice("<!here> team", "<!channel> see <https://x.test|this>", false));

        assertThat(json(message.blocks()) + message.text())
                .doesNotContain("<!channel>").doesNotContain("<!here>").doesNotContain("<https://x.test")
                .contains("&lt;!channel&gt;").contains("&lt;!here&gt;");
    }

    @Test
    void slackDoesNotAutoLinkOrAutoMentionAnything() {
        String json = json(SlackMessages.question(notice("Team", "@channel see #general and www.evil.test", false)).blocks())
                + json(SlackMessages.asked("Team", "@here").blocks())
                + json(SlackMessages.result("answered", Optional.of("@everyone")).blocks());

        assertThat(json).contains("\"verbatim\":true").doesNotContain("\"verbatim\":false");
    }

    @Test
    void aHandledQuestionHasNoButtonsAndSaysWhatHappened() {
        SlackMessage handled = SlackMessages.handled("Frontend lead", "Ready? <!here>", "Answered");

        assertThat(handled.blocks()).noneMatch(ActionsBlock.class::isInstance);
        assertThat(json(handled.blocks())).contains("Frontend lead").contains("Ready? &lt;!here&gt;").contains("Answered");
        assertThat(handled.text()).contains("Answered");
    }

    @Test
    void aFailedAskSaysWhyAndEscapesIt() {
        SlackMessage failed = SlackMessages.askFailed("VP Engineering", "Who? <@U1>", "no node you can ask at");

        assertThat(json(failed.blocks())).contains("VP Engineering").contains("Who? &lt;@U1&gt;")
                .contains("no node you can ask at");
        assertThat(failed.text()).containsIgnoringCase("could not");
    }

    @Test
    void theAskersCopyNamesTheNodeAndQuotesTheQuestion() {
        SlackMessage asked = SlackMessages.asked("VP Engineering", "Who is on call? <@U999>");

        assertThat(json(asked.blocks())).contains("VP Engineering").contains("Who is on call? &lt;@U999&gt;");
        assertThat(asked.text()).contains("VP Engineering");
    }

    @Test
    void anUnansweredCaseSaysNobodyCouldAnswerNotThatSomethingFailed() {   // #16
        SlackMessage message = SlackMessages.result("unanswered", Optional.of("No answer from: frontend_lead"));

        assertThat(message.text()).startsWith("Nobody could answer your question.");
        assertThat(json(message.blocks())).contains("Nobody could answer your question.")
                .doesNotContain("could not be answered");
    }

    @Test
    void theResultStatesTheOutcomeAndCarriesTheAnswer() {
        assertThat(SlackMessages.result("answered", Optional.of("Alice is on call.")).text()).contains("Alice is on call.");
        assertThat(json(SlackMessages.result("partially_answered", Optional.of("Some.")).blocks()))
                .containsIgnoringCase("partial");
        assertThat(json(SlackMessages.result("failed", Optional.empty()).blocks()))
                .containsIgnoringCase("could not be answered");
    }

    @Test
    void aLongAnswerIsSplitIntoSectionsWithinSlackLimits() {
        String answer = ("line of the answer\n").repeat(600);   // about 11 400 characters

        List<LayoutBlock> blocks = SlackMessages.result("answered", Optional.of(answer)).blocks();

        assertThat(blocks.size()).isBetween(5, 50);
        assertThat(json(blocks)).contains("line of the answer");
        assertThat(SlackMessages.result("answered", Optional.of(answer)).text()).hasSizeLessThanOrEqualTo(3000);
    }

    @Test
    void aVeryLongAnswerIsCutWithANote() {
        String answer = "z ".repeat(200_000);

        List<LayoutBlock> blocks = SlackMessages.result("answered", Optional.of(answer)).blocks();

        assertThat(blocks.size()).isLessThanOrEqualTo(50);
        assertThat(json(blocks)).containsIgnoringCase("characters not shown");
    }

    // ------------------------------------------------------------------ helpers

    // ------------------------------------------------------------------ reviews (ADR-0022)

    private static final Instant WINDOW = Instant.parse("2026-12-12T18:00:00Z");

    @Test
    void aReviewNoticeCountsWhatIsHeldButQuotesNoneOfItAndOffersReviewAndApprove() {
        SlackMessage message = SlackMessages.review(review(false), new ReviewSummary(3, 1, "release_marked", WINDOW));

        String json = json(message.blocks());
        assertThat(json).contains("vp_eng").contains("Is engineering ready?")
                .contains("1 conflict").contains("3 statements held")
                .contains("<!date^" + DUE.getEpochSecond() + "^").contains("<!date^" + WINDOW.getEpochSecond() + "^")
                .contains("goes up marked as not reviewed")
                .contains("\"action_id\":\"" + SlackMessages.REVIEW_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.APPROVE_ACTION + "\"")
                .contains("\"value\":\"" + REQUEST + "\"");
        assertThat(message.text()).contains("review").contains("vp_eng");
    }

    @Test
    void approvingFromTheDmAsksForConfirmationFirst() {
        ActionsBlock actions = (ActionsBlock) SlackMessages.review(review(false),
                new ReviewSummary(3, 1, "release_marked", WINDOW)).blocks().getLast();
        assertThat(json(List.of(actions))).contains("\"confirm\"").contains("as it is");
    }

    @Test
    void aReviewNoticeSaysWhatHappensIfNobodyDecides() {
        assertThat(json(SlackMessages.review(review(false), new ReviewSummary(2, 2, "withhold_held", WINDOW)).blocks()))
                .contains("2 conflicts").contains("2 statements held").contains("the held statements are withheld");
        assertThat(json(SlackMessages.review(review(false), new ReviewSummary(1, 1, "withhold_all", WINDOW)).blocks()))
                .contains("1 statement held").contains("nothing goes up");
        assertThat(SlackMessages.review(review(true), new ReviewSummary(1, 1, "withhold_all", WINDOW)).text())
                .containsIgnoringCase("reminder");
    }

    @Test
    void aToolReviewNoticeOffersApproveAllAndWithholdAllEachConfirmedAndQuotesNothing() {   // ADR-0025 §5
        SlackMessage message = SlackMessages.review(review(false), new ReviewSummary(2, 0, "withhold_held", WINDOW, true));

        String json = json(message.blocks());
        assertThat(json).contains("vp_eng").contains("Is engineering ready?")
                .contains("your access").contains("2 statements")
                .contains("<!date^" + WINDOW.getEpochSecond() + "^").contains("they are withheld")
                .contains("one by one")
                .contains("\"action_id\":\"" + SlackMessages.APPROVE_ALL_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.WITHHOLD_ALL_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.REVIEW_ACTION + "\"")   // ADR-0025 §8d
                .doesNotContain("\"action_id\":\"" + SlackMessages.APPROVE_ACTION + "\"")
                .doesNotContain("conflict");
        ActionsBlock actions = (ActionsBlock) message.blocks().getLast();
        assertThat(actions.getElements()).hasSize(3);
        assertThat(actions.getElements().subList(1, 3)).as("Approve all and Withhold all").allSatisfy(button ->
                assertThat(json(List.of(ActionsBlock.builder().elements(List.of(button)).build()))).contains("\"confirm\""));
    }

    @Test
    void aDecidedReviewHasNoButtonsAndSaysWhatHappened() {
        SlackMessage handled = SlackMessages.reviewHandled("vp_eng", "Ready? <!here>", "Approved");

        assertThat(handled.blocks()).noneMatch(ActionsBlock.class::isInstance);
        assertThat(json(handled.blocks())).contains("Approved").contains("&lt;!here&gt;");
    }

    // ------------------------------------------------------------------ hybrid drafts (ADR-0023)

    private static final Instant DEADLINE = Instant.parse("2026-12-13T09:00:00Z");

    @Test
    void aDraftToApproveShowsTheDraftWithApproveEditAndDecline() {
        SlackMessage message = SlackMessages.draft(notice("Frontend lead", "Is the checkout UI ready?", false),
                "The checkout UI is done.", Optional.of(DEADLINE));

        String json = json(message.blocks());
        assertThat(json).contains("Frontend lead").contains("Is the checkout UI ready?").contains("The checkout UI is done.")
                .contains("<!date^" + DUE.getEpochSecond() + "^").contains("<!date^" + DEADLINE.getEpochSecond() + "^")
                .contains("goes up marked as not reviewed")
                .contains("\"action_id\":\"" + SlackMessages.APPROVE_DRAFT_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.EDIT_ACTION + "\"")
                .contains("\"action_id\":\"" + SlackMessages.DECLINE_ACTION + "\"")
                .contains("\"value\":\"" + REQUEST + "\"");
        assertThat(message.text()).containsIgnoringCase("draft").contains("Frontend lead");
        assertThat(SlackMessages.draft(notice("Frontend lead", "Ready?", true), "Done.", Optional.of(DEADLINE)).text())
                .containsIgnoringCase("reminder");
    }

    @Test
    void approvingADraftFromTheDmAsksForConfirmationFirst() {
        ActionsBlock actions = (ActionsBlock) SlackMessages.draft(notice("Frontend lead", "Ready?", false), "Done.",
                Optional.of(DEADLINE)).blocks().getLast();
        assertThat(json(List.of(actions))).contains("\"confirm\"").contains("as it is");
    }

    @Test
    void aDraftIsEscapedAndALongOneIsCut() {
        SlackMessage escaped = SlackMessages.draft(notice("Frontend lead", "Ready?", false), "<!here> done",
                Optional.empty());
        assertThat(json(escaped.blocks())).doesNotContain("<!here>").contains("&lt;!here&gt;");

        List<LayoutBlock> blocks = SlackMessages.draft(notice("Frontend lead", "Ready?", false), "x".repeat(100_000),
                Optional.empty()).blocks();
        assertThat(blocks.size()).isLessThanOrEqualTo(50);
        assertThat(json(blocks)).containsIgnoringCase("characters not shown");
    }

    @Test
    void aQuestionWithNotesShowsThemAsContextThatDoesNotGoUp() {
        SlackMessage message = SlackMessages.question(notice("Frontend lead", "Ready?", false),
                Optional.of("The checkout UI is done."), Optional.empty());

        String json = json(message.blocks());
        assertThat(json).contains("The checkout UI is done.").contains("don't go up")
                .contains("\"action_id\":\"" + SlackMessages.ANSWER_ACTION + "\"")
                .doesNotContain(SlackMessages.APPROVE_DRAFT_ACTION);
    }

    @Test
    void aQuestionTheAgentCouldNotDraftSaysWhy() {
        SlackMessage message = SlackMessages.question(notice("Frontend lead", "Ready?", false), Optional.empty(),
                Optional.of("My charter says nothing about <!here> checkout."));

        assertThat(json(message.blocks())).contains("couldn't draft")
                .contains("My charter says nothing about &lt;!here&gt; checkout.");
    }

    private static HumanTaskNotice review(boolean reminder) {
        return new HumanTaskNotice(UUID.randomUUID(), REQUEST, UUID.randomUUID(), UUID.randomUUID(), "vp_eng",
                "Is engineering ready?", DUE, reminder, true);
    }

    private static HumanTaskNotice notice(String node, String question, boolean reminder) {
        return new HumanTaskNotice(UUID.randomUUID(), REQUEST, UUID.randomUUID(), UUID.randomUUID(), node, question, DUE,
                reminder);
    }

    /** The blocks as Slack receives them, with Gson's HTML-safe escapes undone so the test reads plain text. */
    private static String json(List<LayoutBlock> blocks) {
        return GsonFactory.createSnakeCase().toJson(blocks)
                .replace("\\u003c", "<").replace("\\u003e", ">").replace("\\u0026", "&").replace("\\u003d", "=")
                .replace("\\u0027", "'");
    }
}
