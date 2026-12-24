package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.orchestration.notify.HumanTaskNotice;
import com.slack.api.util.json.GsonFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC10-11: questions arrive as DMs; failures fall back or retry, and retries don't double-post. */
class SlackHumanTaskNotifierIT {

    private final SlackFixture org = new SlackFixture();
    private final FakeSlackApi slack = new FakeSlackApi();
    private final List<HumanTaskNotice> fallback = new ArrayList<>();
    private final SlackHumanTaskNotifier notifier = new SlackHumanTaskNotifier(SlackFixture.TRANSACTIONS,
            new SlackIdentities(SlackFixture.TRANSACTIONS, slack, org.workspace), slack, fallback::add);

    @Test
    void aLinkedRecipientGetsTheQuestionAsADmWithButtonsAndTheRequestRemembersIt() {
        slack.member(org.member("U1"));

        notifier.notify(notice(false));

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            assertThat(posted.threadTs()).isEmpty();
            assertThat(posted.message().text()).contains("Frontend lead").contains("Is the checkout UI ready?");
        });
        String[] delivery = org.delivery();
        assertThat(delivery[0]).isEqualTo("slack");
        assertThat(delivery[1]).contains("\"channel\": \"D-U1\"").contains("\"ts\": \"" + slack.posts.getFirst().ref().ts() + "\"");
        assertThat(fallback).isEmpty();
    }

    @Test
    void aRetriedNoticeDoesNotPostTwiceButAReminderDoes() {
        slack.member(org.member("U1"));

        notifier.notify(notice(false));
        notifier.notify(notice(false));
        assertThat(slack.posts).hasSize(1);

        notifier.notify(notice(true));
        assertThat(slack.posts).hasSize(2);
        assertThat(slack.posts.getLast().message().text()).containsIgnoringCase("reminder");
    }

    @Test
    void aRecipientWhoIsNotInSlackFallsBackAndTheRequestStaysOnTheWeb() {
        notifier.notify(notice(false));

        assertThat(slack.posts).isEmpty();
        assertThat(fallback).hasSize(1);
        assertThat(org.delivery()[0]).isEqualTo("web");
        assertThat(org.delivery()[1]).isNull();
    }

    @Test
    void aPermanentSlackErrorFallsBackInsteadOfRetrying() {
        slack.member(org.member("U1"));
        slack.failure = new SlackException(SlackException.Kind.PERMANENT, "slack: not_authed");

        notifier.notify(notice(false));

        assertThat(fallback).hasSize(1);
        assertThat(org.delivery()[0]).isEqualTo("web");
    }

    @Test
    void aTransientSlackErrorIsThrownSoTheActivityRetries() {
        slack.member(org.member("U1"));
        slack.failure = new SlackException(SlackException.Kind.TRANSIENT, "slack: ratelimited");

        assertThatThrownBy(() -> notifier.notify(notice(false)))
                .isInstanceOfSatisfying(SlackException.class, e -> assertThat(e.retryable()).isTrue());
        assertThat(fallback).isEmpty();
    }

    // ------------------------------------------------------------------ reviews (ADR-0022)

    @Test
    void aReviewArrivesAsANoticeWithReviewAndApproveButtonsButNoClaims() {
        slack.member(org.member("U1"));
        org.holdForReview();

        notifier.notify(reviewNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            assertThat(posted.message().text()).containsIgnoringCase("review").contains("Frontend lead");
            String blocks = GsonFactory.createSnakeCase().toJson(posted.message().blocks());
            assertThat(blocks).contains("3 statements held").contains("1 conflict")
                    .contains(SlackMessages.REVIEW_ACTION).contains(SlackMessages.APPROVE_ACTION);
        });
        assertThat(org.delivery()[0]).isEqualTo("slack");
        assertThat(fallback).isEmpty();
    }

    @Test
    void aToolReviewArrivesWithApproveAllAndWithholdAll() {   // ADR-0025 §5
        slack.member(org.member("U1"));
        org.holdForReview(true);

        notifier.notify(reviewNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            String blocks = GsonFactory.createSnakeCase().toJson(posted.message().blocks());
            assertThat(blocks).contains("3 statements").contains("your access")
                    .contains(SlackMessages.APPROVE_ALL_ACTION).contains(SlackMessages.WITHHOLD_ALL_ACTION)
                    .contains(SlackMessages.REVIEW_ACTION);   // the modal, ADR-0025 §8d
        });
    }

    @Test
    void aReviewWhoseHoldIsGoneIsNotPosted() {
        slack.member(org.member("U1"));   // no hold: it ended before the notice went out

        notifier.notify(reviewNotice());

        assertThat(slack.posts).isEmpty();
        assertThat(fallback).isEmpty();
    }

    // ------------------------------------------------------------------ hybrid drafts (ADR-0023)

    @Test
    void aDraftToApproveArrivesWithTheDraftAndApproveEditDecline() {
        slack.member(org.member("U1"));
        org.drafted("The checkout UI is done.", true);

        notifier.notify(questionNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            String blocks = GsonFactory.createSnakeCase().toJson(posted.message().blocks());
            assertThat(blocks).contains("The checkout UI is done.").contains(SlackMessages.APPROVE_DRAFT_ACTION)
                    .contains(SlackMessages.EDIT_ACTION).contains(SlackMessages.DECLINE_ACTION);
        });
    }

    @Test
    void aPartialDraftSaysWhatItDoesNotCover() {   // ADR-0024
        slack.member(org.member("U1"));
        org.drafted("QA passed.", true,
                "[{\"node\": \"Frontend lead\", \"reason\": \"not_covered\", \"text\": \"the accessibility review\"}]");

        notifier.notify(questionNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            String blocks = GsonFactory.createSnakeCase().toJson(posted.message().blocks());
            assertThat(blocks).contains("QA passed.").contains("Not covered:")
                    .contains("- Frontend lead: the accessibility review");
        });
    }

    @Test
    void aQuestionWithNotesArrivesWithThem() {
        slack.member(org.member("U1"));
        org.drafted("The checkout UI is done.", false);

        notifier.notify(questionNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted -> {
            String blocks = GsonFactory.createSnakeCase().toJson(posted.message().blocks());
            assertThat(blocks).contains("The checkout UI is done.").contains(SlackMessages.ANSWER_ACTION)
                    .doesNotContain(SlackMessages.APPROVE_DRAFT_ACTION);
        });
    }

    @Test
    void aQuestionTheAgentCouldNotDraftSaysWhy() {
        slack.member(org.member("U1"));
        org.agentCouldNotDraft("My charter says nothing about checkout.");

        notifier.notify(questionNotice());

        assertThat(slack.postsTo("D-U1")).singleElement().satisfies(posted ->
                // Gson writes the apostrophe as \u0027 (HTML-safe JSON); Slack reads it back as one.
                assertThat(GsonFactory.createSnakeCase().toJson(posted.message().blocks()).replace("\\u0027", "'"))
                        .contains("couldn't draft").contains("My charter says nothing about checkout."));
    }

    private HumanTaskNotice questionNotice() {
        return new HumanTaskNotice(org.tenant.value(), org.request, org.user, org.caseId, "Frontend lead",
                "Is the checkout UI ready?", Instant.now().plusSeconds(3600), false);
    }

    private HumanTaskNotice reviewNotice() {
        return new HumanTaskNotice(org.tenant.value(), org.request, org.user, org.caseId, "Frontend lead",
                "Is the checkout UI ready?", Instant.now().plusSeconds(3600), false, true);
    }

    private HumanTaskNotice notice(boolean reminder) {
        return new HumanTaskNotice(org.tenant.value(), org.request, org.user, org.caseId, "Frontend lead",
                "Is the checkout UI ready?", Instant.now().plusSeconds(3600), reminder);
    }
}
