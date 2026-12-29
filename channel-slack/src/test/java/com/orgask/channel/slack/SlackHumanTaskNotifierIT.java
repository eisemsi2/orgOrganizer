package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.TenantId;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.RequestClosed;
import com.slack.api.util.json.GsonFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC10-11: questions arrive as DMs; failures fall back or retry, and retries don't double-post. */
class SlackHumanTaskNotifierIT {

    private final SlackFixture org = new SlackFixture();
    private final FakeSlackApi slack = new FakeSlackApi();
    private final List<HumanTaskNotice> fallback = new ArrayList<>();
    private Supplier<Optional<TenantId>> company = () -> Optional.of(org.tenant);
    private final SlackHumanTaskNotifier notifier = new SlackHumanTaskNotifier(SlackFixture.TRANSACTIONS,
            new SlackIdentities(SlackFixture.TRANSACTIONS, slack, org.workspace), slack,
            () -> company.get(), fallback::add);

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
    void anotherCompanysQuestionsNeverReachThisWorkspace() {   // the same person can work for both
        slack.member(org.member("U1"));
        company = () -> Optional.of(TenantId.generate());
        notifier.notify(notice(false));
        company = () -> {
            throw new IllegalStateException("more than one company");
        };
        notifier.notify(notice(false));

        assertThat(slack.calls).as("not even linked").isEmpty();
        assertThat(fallback).as("they still find it in their inbox").hasSize(2);
    }

    @Test
    void aDmClosedWithoutTheRecipientLosesItsButtonsAndSaysWhy() {   // #17
        slack.member(org.member("U1"));
        notifier.notify(notice(false));
        MessageRef posted = slack.posts.getFirst().ref();

        notifier.closed(new RequestClosed(org.tenant.value(), org.request, RequestClosed.Reason.CANCELLED));

        SlackMessage replaced = slack.updates.get(posted);
        assertThat(replaced).isNotNull();
        String json = GsonFactory.createSnakeCase().toJson(replaced.blocks());
        assertThat(json).as("no buttons left").doesNotContain("\"type\":\"actions\"")
                .contains("Is the checkout UI ready?").contains("someone else answered or decided");

        notifier.closed(new RequestClosed(org.tenant.value(), org.request, RequestClosed.Reason.EXPIRED));
        assertThat(GsonFactory.createSnakeCase().toJson(slack.updates.get(posted).blocks()))
                .contains("Closed: the deadline passed");
    }

    @Test
    void aReminderRetiresTheEarlierDmSoOnlyOneHasButtons() {   // #17, review finding
        slack.member(org.member("U1"));
        notifier.notify(notice(false));
        MessageRef first = slack.posts.getFirst().ref();

        notifier.notify(notice(true));

        String json = GsonFactory.createSnakeCase().toJson(slack.updates.get(first).blocks());
        assertThat(json).doesNotContain("\"type\":\"actions\"").contains("use the newer message");
        notifier.closed(new RequestClosed(org.tenant.value(), org.request, RequestClosed.Reason.EXPIRED));
        assertThat(slack.updates).as("the reminder is the one closed now").containsKey(slack.posts.getLast().ref());
    }

    @Test
    void aRequestNeverPostedToSlackIsLeftAloneWhenItCloses() {   // #17
        notifier.closed(new RequestClosed(org.tenant.value(), org.request, RequestClosed.Reason.EXPIRED));

        assertThat(slack.updates).isEmpty();
    }

    @Test
    void anEscalatedRequestSaysWhoHadItAndWhenItLapsed() {   // #17
        slack.member(org.member("U1"));
        org.escalatedFrom("priya@acme.test", "Priya");

        notifier.notify(notice(false));

        String json = GsonFactory.createSnakeCase().toJson(slack.posts.getFirst().message().blocks());
        assertThat(json).contains("Escalated to you").contains("Priya").contains("!date^");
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
