package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.ReviewView;
import com.slack.api.model.block.InputBlock;
import com.slack.api.model.view.View;
import com.slack.api.util.json.GsonFactory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The review modal (ADR-0022): what a reviewer sees when they open a held answer. */
class SlackViewsTest {

    private static final UUID REQUEST = UUID.randomUUID();

    @Test
    void theReviewModalShowsTheClaimsWhereTheyComeFromAndHowSureTheModelIsOfTheConflict() {
        View modal = SlackViews.review("metadata", view(0, true));

        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.REVIEW_CALLBACK);
        assertThat(modal.getPrivateMetadata()).isEqualTo("metadata");
        assertThat(json(modal)).contains("Is engineering ready?")
                .contains("The web app is on track.").contains("frontend_lead").contains("internal")
                .contains("Backend has two blockers.").contains("backend_bot").contains("confidential")
                .contains("Conflict").contains("80% sure").contains("Frontend on track; backend has blockers.")
                .doesNotContain("unreviewed");
        assertThat(inputs(modal)).containsExactly(SlackViews.REWRITE);
        assertThat(modal.getSubmit().getText()).isEqualTo("Send answer");
    }

    @Test
    void heldStatementsTheReviewerMayNotSeeAreCountedNotShown() {
        assertThat(json(SlackViews.review("m", view(2, true)))).contains("2 held statements aren't shown")
                .contains("unreviewed");
    }

    @Test
    void withNothingHeldInSightThereIsNothingToWriteOnlyToApprove() {
        View modal = SlackViews.review("m", new ReviewView(REQUEST, UUID.randomUUID(), UUID.randomUUID(), "vp_eng",
                "Is engineering ready?", "pending", Instant.now(), Instant.now(), List.of(), 3));

        assertThat(inputs(modal)).isEmpty();
        assertThat(modal.getSubmit()).isNull();
        assertThat(json(modal)).contains("3 held statements aren't shown").contains("Approve");
    }

    @Test
    void theEditModalIsPrefilledWithTheDraftAndSubmitsAsAnAnswer() {   // ADR-0023
        View view = SlackViews.edit("meta", "Frontend lead", "Is the checkout UI ready?", "The checkout UI is done.");

        assertThat(view.getCallbackId()).isEqualTo(SlackViews.ANSWER_CALLBACK);
        assertThat(json(view)).contains("\"initial_value\":\"The checkout UI is done.\"")
                .contains("Is the checkout UI ready?");
    }

    @Test
    void aDraftTooLongForSlackIsNotPrefilledAndTheModalSaysSo() {
        View view = SlackViews.edit("meta", "Frontend lead", "Ready?", "x".repeat(SlackText.MAX_SECTION + 1));

        assertThat(json(view)).doesNotContain("initial_value").contains("too long");
    }

    @Test
    void claimTextIsEscaped() {
        ReviewView hostile = new ReviewView(REQUEST, UUID.randomUUID(), UUID.randomUUID(), "<!here>", "<!channel>?",
                "pending", Instant.now(), Instant.now(), List.of(new ReviewView.Claim(UUID.randomUUID(),
                        "<https://evil.test|click>", "internal", List.of(), List.of("<!everyone>"), true, null)), 0);

        assertThat(json(SlackViews.review("m", hostile))).doesNotContain("<!here>").doesNotContain("<!channel>")
                .doesNotContain("<https://evil.test").doesNotContain("<!everyone>").contains("&lt;!here&gt;");
    }

    private static ReviewView view(int unseen, boolean held) {
        return new ReviewView(REQUEST, UUID.randomUUID(), UUID.randomUUID(), "vp_eng", "Is engineering ready?",
                "pending", Instant.now(), Instant.now(), List.of(
                        new ReviewView.Claim(UUID.randomUUID(), "The web app is on track.", "internal", List.of(),
                                List.of("frontend_lead"), held, null),
                        new ReviewView.Claim(UUID.randomUUID(), "Backend has two blockers.", "confidential",
                                List.of("hr"), List.of("backend_bot"), held, null),
                        new ReviewView.Claim(UUID.randomUUID(), "Frontend on track; backend has blockers.",
                                "confidential", List.of("hr"), List.of("frontend_lead", "backend_bot"), held, 0.8)),
                unseen);
    }

    private static List<String> inputs(View view) {
        return view.getBlocks().stream().filter(InputBlock.class::isInstance)
                .map(block -> ((InputBlock) block).getBlockId()).toList();
    }

    private static String json(View view) {
        return GsonFactory.createSnakeCase().toJson(view).replace("\\u003c", "<").replace("\\u003e", ">")
                .replace("\\u0026", "&").replace("\\u0027", "'").replace("\\u003d", "=");
    }
}
