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

    // ------------------------------------------------------------------ tool reviews (ADR-0025 §8d)

    private static final UUID ISSUE = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID WEB = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    @Test
    void aToolReviewModalShowsGroupsClaimsEvidenceSummariesAndWhereItGoes() {   // AC25
        View modal = SlackViews.toolReview("meta", toolView(List.of(
                toolClaim(ISSUE, "A security issue is open (#42).", "g1", "One security issue is open."),
                toolClaim(WEB, "The web repo has 3 open bugs.", "g2", null))));

        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.TOOL_REVIEW_CALLBACK);
        assertThat(modal.getPrivateMetadata()).isEqualTo("meta");
        assertThat(inputs(modal)).containsExactly("group:g1", "claim:" + ISSUE, "text:" + ISSUE,
                "group:g2", "claim:" + WEB, "text:" + WEB);
        assertThat(json(modal)).contains("GitHub · acme/payments-api").contains("GitHub · acme/web")
                .contains("A security issue is open (#42).").contains("list_issues").contains("Card numbers logged")
                .contains("One security issue is open.")
                .contains("vp_eng").contains("priya").contains("view the case")
                .contains("\"value\":\"approve\"").contains("\"value\":\"rewrite\"")
                .contains("\"value\":\"withhold\"").contains("\"value\":\"summary\"");
        assertThat(modal.getSubmit().getText()).isEqualTo("Decide");
    }

    @Test
    void sendSummaryIsOfferedOnlyWhereThereIsOne() {
        View modal = SlackViews.toolReview("meta", toolView(List.of(toolClaim(WEB, "Bugs are open.", "g1", null))));

        assertThat(json(modal)).doesNotContain("\"value\":\"summary\"");
    }

    @Test
    void aToolReviewWithMoreThanTenHeldClaimsPointsToTheWebInbox() {   // AC26
        List<ReviewView.Claim> claims = new java.util.ArrayList<>();
        for (int i = 0; i < 11; i++) {
            claims.add(toolClaim(UUID.randomUUID(), "Statement " + i, "g1", null));
        }

        View modal = SlackViews.toolReview("meta", toolView(claims));

        assertThat(inputs(modal)).isEmpty();
        assertThat(modal.getSubmit()).isNull();
        assertThat(json(modal)).contains("11 statements").contains("web inbox").doesNotContain("Statement 0");
    }

    @Test
    void theWorstToolReviewStillFitsSlacksHundredBlocks() {   // review finding: evidence per claim is unbounded
        List<ReviewView.Claim> claims = new java.util.ArrayList<>();
        List<ReviewView.Group> groups = new java.util.ArrayList<>();
        for (int i = 0; i < SlackViews.MAX_TOOL_REVIEW_CLAIMS; i++) {
            UUID id = UUID.randomUUID();
            List<com.orgask.orchestration.EvidenceView> evidence = new java.util.ArrayList<>();
            for (int e = 0; e < 15; e++) {
                evidence.add(new com.orgask.orchestration.EvidenceView("GitHub", "list_issues", "{}", "quote " + e));
            }
            claims.add(new ReviewView.Claim(id, "Statement " + i, "confidential", List.of(), List.of(), true, null,
                    evidence, "Summary " + i, "g" + (i + 1)));
            groups.add(new ReviewView.Group("g" + (i + 1), "GitHub · acme/repo" + i, List.of(id), 1));
        }
        ReviewView review = new ReviewView(REQUEST, UUID.randomUUID(), UUID.randomUUID(), "backend_bot",
                "Is checkout ready?", "pending", Instant.now(), Instant.now(), claims, 0, true, groups,
                new com.orgask.orchestration.GoesUpTo(List.of("vp_eng"), "priya", "Note."));

        View modal = SlackViews.toolReview("meta", review);

        assertThat(modal.getBlocks()).hasSizeLessThanOrEqualTo(100);
        assertThat(modal.getSubmit()).as("still decidable here").isNotNull();
        assertThat(json(modal)).contains("quote 9").doesNotContain("quote 10").contains("5 more");
    }

    @Test
    void toolDataIsShownAsPlainTextNeverAsMarkup() {   // AC28
        ReviewView.Claim hostile = new ReviewView.Claim(ISSUE, "<!here> *bold* <https://evil.test|click>",
                "confidential", List.of(), List.of(), true, null,
                List.of(new com.orgask.orchestration.EvidenceView("GitHub", "list_issues", "{}", "<!channel> _x_")),
                "<!everyone> ~y~", "g1");

        String json = json(SlackViews.toolReview("meta", toolView(List.of(hostile))));

        assertThat(json).contains("{\"type\":\"plain_text\",\"text\":\"<!here> *bold* <https://evil.test|click>\"")
                .doesNotContain("\"type\":\"mrkdwn\",\"text\":\"<!here>")
                .doesNotContain("mrkdwn\",\"text\":\"<!channel>").doesNotContain("mrkdwn\",\"text\":\"<!everyone>");
        assertThat(json.replaceAll("\"type\":\"plain_text\",\"text\":\"[^\"]*\"", ""))
                .as("outside plain text, nothing unescaped").doesNotContain("<!here>").doesNotContain("<!channel>")
                .doesNotContain("<!everyone>");
    }

    private static ReviewView toolView(List<ReviewView.Claim> claims) {
        List<ReviewView.Group> groups = claims.stream().map(ReviewView.Claim::groupId).distinct()
                .map(id -> new ReviewView.Group(id, id.equals("g1") ? "GitHub · acme/payments-api" : "GitHub · acme/web",
                        claims.stream().filter(c -> id.equals(c.groupId())).map(ReviewView.Claim::claimId).toList(),
                        (int) claims.stream().filter(c -> id.equals(c.groupId()) && c.summary() != null).count()))
                .toList();
        return new ReviewView(REQUEST, UUID.randomUUID(), UUID.randomUUID(), "backend_bot", "Is checkout ready?",
                "pending", Instant.now(), Instant.now(), claims, 0, true, groups,
                new com.orgask.orchestration.GoesUpTo(List.of("vp_eng"), "priya",
                        "Whoever can view the case at its origin sees it too."));
    }

    private static ReviewView.Claim toolClaim(UUID id, String text, String group, String summary) {
        return new ReviewView.Claim(id, text, "confidential", List.of(), List.of(), true, null,
                List.of(new com.orgask.orchestration.EvidenceView("GitHub", "list_issues",
                        "{\"owner\":\"acme\",\"repo\":\"payments-api\"}", "Card numbers logged")), summary, group);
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
