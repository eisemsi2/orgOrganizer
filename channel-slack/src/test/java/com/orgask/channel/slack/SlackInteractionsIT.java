package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.channel.slack.SlackInputs.AskCommand;
import com.orgask.channel.slack.SlackInputs.ButtonPress;
import com.orgask.channel.slack.SlackInputs.ModalSubmission;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.orchestration.ClaimAction;
import com.orgask.orchestration.ConflictException;
import com.orgask.orchestration.EvidenceView;
import com.orgask.orchestration.GoesUpTo;
import com.orgask.orchestration.NotFoundException;
import com.orgask.orchestration.ReviewView;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.InputBlock;
import com.slack.api.model.block.element.StaticSelectElement;
import com.slack.api.model.view.View;
import com.slack.api.util.json.GsonFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC3, AC6-9, AC12-13: asking and answering from Slack, against real Postgres and a fake Slack. */
class SlackInteractionsIT {

    private static final String COMMAND_CHANNEL = "C0GENERAL";

    private final SlackFixture org = new SlackFixture();
    private final FakeSlackApi slack = new FakeSlackApi();
    private final List<Asked> asks = new ArrayList<>();
    private final List<Answered> answers = new ArrayList<>();
    private final Set<UUID> open = new HashSet<>();
    private RuntimeException askFailure;
    private RuntimeException answerFailure;
    /** Reviews the fake service treats as open for the fixture user, and the decisions it received. */
    private final Set<UUID> openReviews = new HashSet<>();
    private final List<String> decisions = new ArrayList<>();
    /** Whether the fake review is a tool-data review (ADR-0025 §8d), with one held claim {@link #TOOL_CLAIM}. */
    private boolean toolReview;
    private static final UUID TOOL_CLAIM = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    private record Asked(TenantId tenant, UserId asker, UUID node, String question, Optional<Duration> within,
            Map<String, String> channelRef) {}

    private record Answered(UserId user, UUID request, String text, boolean declined) {}

    /** The company, as {@link ServedCompany} finds it; empty until its org is loaded. */
    private Optional<TenantId> company = Optional.of(org.tenant);

    private final SlackInteractions slackUi = new SlackInteractions(
            WorkspaceTenants.single(org.workspace, () -> company),
            new SlackIdentities(SlackFixture.TRANSACTIONS, slack, org.workspace), slack, SlackFixture.TRANSACTIONS,
            new OrgGraphQueries(),
            new SlackInteractions.Asking() {
                @Override
                public UUID ask(TenantId tenant, UserId asker, UUID node, String question, Optional<Duration> within,
                        Map<String, String> ref) {
                    if (askFailure != null) {
                        throw askFailure;
                    }
                    asks.add(new Asked(tenant, asker, node, question, within, ref));
                    return UUID.randomUUID();
                }

                @Override
                public Duration defaultTimeout(TenantId tenant) {
                    return Duration.ofDays(3);
                }
            },
            new SlackInteractions.Answering() {
                @Override
                public boolean isOpen(TenantId tenant, UserId user, UUID requestId) {
                    return open.contains(requestId) && user.value().equals(org.user);
                }

                @Override
                public void answer(TenantId tenant, UserId user, UUID requestId, String text, boolean declined) {
                    if (answerFailure != null) {
                        throw answerFailure;
                    }
                    if (!user.value().equals(org.user)) {
                        throw new NotFoundException("no request " + requestId);   // as HumanTaskService does
                    }
                    answers.add(new Answered(user, requestId, text, declined));
                }
            },
            new SlackInteractions.Reviewing() {
                @Override
                public ReviewView review(TenantId tenant, UserId user, UUID requestId) {
                    requireOpenReview(user, requestId);
                    if (toolReview) {
                        return new ReviewView(requestId, org.caseId, org.task, "Backend bot", "Is checkout ready?",
                                "pending", Instant.now(), Instant.now(), List.of(new ReviewView.Claim(TOOL_CLAIM,
                                        "A security issue is open (#42).", "confidential", List.of(), List.of(), true,
                                        null, List.of(new EvidenceView("GitHub", "list_issues", "{}",
                                                "Card numbers logged")), "One security issue is open.", "g1")),
                                0, true, List.of(new ReviewView.Group("g1", "GitHub · acme/payments-api",
                                        List.of(TOOL_CLAIM), 1)),
                                new GoesUpTo(List.of("VP Engineering"), "Priya", "Whoever can view the case sees it."));
                    }
                    return new ReviewView(requestId, org.caseId, org.task, "Frontend lead", "Is the checkout UI ready?",
                            "pending", Instant.now(), Instant.now(), List.of(new ReviewView.Claim(UUID.randomUUID(),
                                    "Checkout ships Friday.", "internal", List.of(), List.of("qa"), true, null)), 0);
                }

                @Override
                public void approve(TenantId tenant, UserId user, UUID requestId) {
                    requireOpenReview(user, requestId);
                    decisions.add("approve");
                }

                @Override
                public void rewrite(TenantId tenant, UserId user, UUID requestId, String text) {
                    requireOpenReview(user, requestId);
                    decisions.add("rewrite: " + text);
                }

                @Override
                public void decideClaims(TenantId tenant, UserId user, UUID requestId, Map<String, String> groups,
                        List<ClaimAction> claims) {
                    requireOpenReview(user, requestId);
                    if (claims.stream().anyMatch(c -> c.action().equals("rewrite") && c.text() == null)) {
                        throw new IllegalArgumentException("a rewrite needs the summary to send instead");
                    }
                    decisions.add("claims: " + new java.util.TreeMap<>(groups) + " " + claims.stream()
                            .map(c -> c.claimId() + ":" + c.action() + (c.text() == null ? "" : ":" + c.text()))
                            .toList());
                }

                @Override
                public void decideAllClaims(TenantId tenant, UserId user, UUID requestId, String action) {
                    requireOpenReview(user, requestId);
                    decisions.add("all: " + action);
                }

                /** As HumanTaskService does: someone else's request doesn't exist, a decided one is a conflict. */
                private void requireOpenReview(UserId user, UUID requestId) {
                    if (!user.value().equals(org.user)) {
                        throw new NotFoundException("no request " + requestId);
                    }
                    if (!openReviews.contains(requestId)) {
                        throw new ConflictException("request " + requestId + " is no longer open");
                    }
                }
            });

    // ------------------------------------------------------------------ AC3: other workspaces

    @Test
    void beforeTheOrgIsLoadedSlackSaysSoAndAfterwardsItWorks() {
        org.holdNode();
        slack.member(org.member("U1"));
        AskCommand ask = new AskCommand(org.workspace, "U1", COMMAND_CHANNEL, "Ready?", "trigger");
        company = Optional.empty();

        assertThat(slackUi.onAsk(ask)).contains(SlackInteractions.NO_COMPANY);
        assertThat(slackUi.onAsk(new AskCommand("T0OTHER", "U1", COMMAND_CHANNEL, "Ready?", "trigger")))
                .as("another workspace learns nothing").isEmpty();
        assertThat(slack.calls).isEmpty();

        company = Optional.of(org.tenant);
        assertThat(slackUi.onAsk(ask)).as("a modal opens instead").isEmpty();
        assertThat(slack.modals).hasSize(1);
    }

    @Test
    void anythingFromAnotherWorkspaceIsIgnored() {
        slack.member(org.member("U1"));
        org.holdNode();

        assertThat(slackUi.onAsk(new AskCommand("T0OTHER", "U1", COMMAND_CHANNEL, "Ready?", "trigger"))).isEmpty();
        slackUi.onButton(new ButtonPress("T0OTHER", "U1", org.request.toString(), "trigger", "D-U1", "1.1"), false);
        assertThat(slackUi.onReplySubmitted(answerSubmission("T0OTHER", "U1", "Yes."))).isEmpty();

        assertThat(slack.calls).isEmpty();
        assertThat(asks).isEmpty();
        assertThat(answers).isEmpty();
    }

    // ------------------------------------------------------------------ AC6-9: asking

    @Test
    void aHolderOfOneNodeConfirmsInAModalAndTheQuestionStartsADmThread() {
        slack.member(org.member("U1"));
        org.holdNode();

        // ADR-0022 §6: always a modal, so "Answer within" can be chosen; no node to pick when there's only one.
        assertThat(slackUi.onAsk(command("Is the checkout ready?"))).isEmpty();
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.ASK_CALLBACK);
        assertThat(json(modal)).contains("Frontend lead").contains("Is the checkout ready?");
        assertThat(blockIds(modal)).containsExactly(SlackViews.QUESTION, SlackViews.WITHIN);
        assertThat(asks).isEmpty();

        Map<String, String> errors = slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.ASK_CALLBACK, modal.getPrivateMetadata(), Map.of(SlackViews.QUESTION, "Is the checkout ready?")));

        assertThat(errors).isEmpty();
        FakeSlackApi.Posted dm = slack.postsTo("D-U1").getFirst();
        assertThat(dm.message().text()).contains("Frontend lead");
        assertThat(asks).singleElement().satisfies(asked -> {
            assertThat(asked.asker()).isEqualTo(new UserId(org.user));
            assertThat(asked.node()).isEqualTo(org.node);
            assertThat(asked.question()).isEqualTo("Is the checkout ready?");
            assertThat(asked.within()).isEmpty();
            assertThat(asked.channelRef()).isEqualTo(Map.of("provider", "slack", "team", org.workspace,
                    "channel", "D-U1", "ts", dm.ref().ts()));
        });
        assertThat(slack.postsTo(COMMAND_CHANNEL)).isEmpty();
    }

    @Test
    void answerWithinOffersFixedChoicesAndSetsTheCaseTimeout() {   // ADR-0022 AC14
        slack.member(org.member("U1"));
        org.holdNode();
        slackUi.onAsk(command("Is the checkout ready?"));
        View modal = slack.modals.getFirst();

        StaticSelectElement within = (StaticSelectElement) modal.getBlocks().stream()
                .filter(block -> block instanceof InputBlock input && SlackViews.WITHIN.equals(input.getBlockId()))
                .map(block -> ((InputBlock) block).getElement()).findFirst().orElseThrow();
        assertThat(within.getOptions()).extracting(option -> option.getText().getText())
                .containsExactly("1 hour", "1 day", "3 days", "7 days", "14 days", "30 days");
        assertThat(within.getPlaceholder().getText()).isEqualTo("Default: 3 days");

        assertThat(slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1", SlackViews.ASK_CALLBACK,
                modal.getPrivateMetadata(), Map.of(SlackViews.QUESTION, "Ready?", SlackViews.WITHIN, "PT5H"))))
                .containsKey(SlackViews.WITHIN);   // not one of the choices
        assertThat(asks).isEmpty();

        assertThat(slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1", SlackViews.ASK_CALLBACK,
                modal.getPrivateMetadata(), Map.of(SlackViews.QUESTION, "Ready?", SlackViews.WITHIN,
                        Duration.ofDays(7).toString())))).isEmpty();
        assertThat(asks).singleElement().satisfies(asked -> assertThat(asked.within()).hasValue(Duration.ofDays(7)));
    }

    @Test
    void aHolderOfSeveralNodesPicksOneInAModalWithTheQuestionPrefilled() {
        slack.member(org.member("U1"));
        UUID other = org.holdNodes("Acting VP Product");

        assertThat(slackUi.onAsk(command("Is the checkout ready?"))).isEmpty();

        View picker = slack.modals.getFirst();
        assertThat(picker.getCallbackId()).isEqualTo(SlackViews.ASK_CALLBACK);
        assertThat(blockIds(picker)).containsExactly(SlackViews.NODE, SlackViews.QUESTION, SlackViews.WITHIN);
        StaticSelectElement select = (StaticSelectElement) ((InputBlock) picker.getBlocks().getFirst()).getElement();
        assertThat(select.getOptions()).extracting(option -> option.getValue())
                .containsExactly(other.toString(), org.node.toString());
        assertThat(json(picker)).contains("Is the checkout ready?");
        assertThat(asks).isEmpty();

        Map<String, String> errors = slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.ASK_CALLBACK, "", Map.of(SlackViews.NODE, other.toString(), SlackViews.QUESTION, "Ready now?")));

        assertThat(errors).isEmpty();
        assertThat(asks).singleElement().satisfies(asked -> {
            assertThat(asked.node()).isEqualTo(other);
            assertThat(asked.question()).isEqualTo("Ready now?");
        });
    }

    @Test
    void aPickedNodeThePersonDoesNotHoldIsRefused() {
        slack.member(org.member("U1"));
        org.holdNodes("Acting VP Product");

        Map<String, String> errors = slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.ASK_CALLBACK, "", Map.of(SlackViews.NODE, UUID.randomUUID().toString(), SlackViews.QUESTION, "Q?")));

        assertThat(errors).containsKey(SlackViews.NODE);
        assertThat(asks).isEmpty();
        assertThat(slack.posts).isEmpty();
    }

    @Test
    void peopleWhoCannotAskAreToldWhyAndNothingIsCreated() {
        slack.member(org.member("U1"));

        assertThat(slackUi.onAsk(new AskCommand(org.workspace, "U404", COMMAND_CHANNEL, "Ready?", "t")))
                .hasValueSatisfying(text -> assertThat(text).containsIgnoringCase("not set up"));
        assertThat(slackUi.onAsk(command("Ready?")))
                .hasValueSatisfying(text -> assertThat(text).containsIgnoringCase("don't hold"));
        org.holdNode();
        assertThat(slackUi.onAsk(command("   "))).hasValueSatisfying(text -> assertThat(text).contains("/orgask"));
        assertThat(slackUi.onAsk(command("x".repeat(3001)))).hasValueSatisfying(text -> assertThat(text).contains("3000"));

        assertThat(asks).isEmpty();
        assertThat(slack.posts).isEmpty();
    }

    @Test
    void whenAskingFailsTheDmSaysWhy() {
        slack.member(org.member("U1"));
        org.holdNode();
        askFailure = new NotFoundException("no node you can ask at");
        slackUi.onAsk(command("Ready?"));

        Map<String, String> errors = slackUi.onAskSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.ASK_CALLBACK, slack.modals.getFirst().getPrivateMetadata(), Map.of(SlackViews.QUESTION, "Ready?")));

        FakeSlackApi.Posted dm = slack.postsTo("D-U1").getFirst();
        assertThat(slack.updates.get(dm.ref()).text()).containsIgnoringCase("could not ask");
        // On the question: a one-node modal has no node field, and Slack refuses errors for blocks it doesn't have.
        assertThat(errors.get(SlackViews.QUESTION)).containsIgnoringCase("could not ask");
    }

    // ------------------------------------------------------------------ AC12-13: answering

    @Test
    void answerOpensAModalAndSubmittingRecordsItAndClosesTheDm() {
        slack.member(org.member("U1"));
        open.add(org.request);

        slackUi.onButton(press("U1"), false);
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.ANSWER_CALLBACK);
        assertThat(json(modal)).contains("Is the checkout UI ready?");

        Map<String, String> errors = slackUi.onReplySubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.ANSWER_CALLBACK, modal.getPrivateMetadata(), Map.of(SlackViews.ANSWER, " Yes, shipped. ")));

        assertThat(errors).isEmpty();
        assertThat(answers).containsExactly(new Answered(new UserId(org.user), org.request, "Yes, shipped.", false));
        SlackMessage closed = slack.updates.get(new MessageRef("D-U1", "1700000000.000100"));
        assertThat(closed.text()).contains("Answered");
        assertThat(closed.blocks()).noneMatch(ActionsBlock.class::isInstance);
    }

    @Test
    void declineAsksForAReasonAndRecordsADecline() {
        slack.member(org.member("U1"));
        open.add(org.request);

        slackUi.onButton(press("U1"), true);
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.DECLINE_CALLBACK);

        slackUi.onReplySubmitted(new ModalSubmission(org.workspace, "U1", SlackViews.DECLINE_CALLBACK,
                modal.getPrivateMetadata(), Map.of(SlackViews.REASON, "Not my area.")));

        assertThat(answers).containsExactly(new Answered(new UserId(org.user), org.request, "Not my area.", true));
        assertThat(slack.updates.values()).singleElement().satisfies(m -> assertThat(m.text()).contains("Declined"));
    }

    @Test
    void aQuestionThatIsNoLongerOpenSaysSoAndRecordsNothing() {
        slack.member(org.member("U1"));

        slackUi.onButton(press("U1"), false);
        assertThat(json(slack.modals.getFirst())).contains(SlackInteractions.NO_LONGER_OPEN);

        answerFailure = new ConflictException("request is no longer open");
        Map<String, String> errors = slackUi.onReplySubmitted(answerSubmission(org.workspace, "U1", "Late answer."));

        assertThat(errors).containsEntry(SlackViews.ANSWER, SlackInteractions.NO_LONGER_OPEN);
        assertThat(answers).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    @Test
    void someoneElseCannotAnswerAnotherPersonsQuestion() {
        UUID other = org.otherUser("dana@acme.test");
        slack.member(org.member("U1")).member(new SlackUser("U2", org.workspace, Optional.of("dana@acme.test"), false, false, false));
        open.add(org.request);

        Map<String, String> errors = slackUi.onReplySubmitted(answerSubmission(org.workspace, "U2", "Hijacked."));

        assertThat(errors).containsEntry(SlackViews.ANSWER, SlackInteractions.NO_LONGER_OPEN);
        assertThat(answers).isEmpty();
        assertThat(other).isNotEqualTo(org.user);
    }

    @Test
    void anEmptyAnswerIsAFieldError() {
        slack.member(org.member("U1"));
        open.add(org.request);

        assertThat(slackUi.onReplySubmitted(answerSubmission(org.workspace, "U1", "  "))).containsKey(SlackViews.ANSWER);
        assertThat(answers).isEmpty();
    }

    // ------------------------------------------------------------------ reviews (ADR-0022 AC16)

    @Test
    void reviewOpensTheHeldAnswerAndWritingTheAnswerRecordsItAndClosesTheDm() {
        slack.member(org.member("U1"));
        openReviews.add(org.request);

        slackUi.onReviewButton(press("U1"));
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.REVIEW_CALLBACK);
        assertThat(json(modal)).contains("Checkout ships Friday.");

        Map<String, String> errors = slackUi.onReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.REVIEW_CALLBACK, modal.getPrivateMetadata(), Map.of(SlackViews.REWRITE, " Ships Monday. ")));

        assertThat(errors).isEmpty();
        assertThat(decisions).containsExactly("rewrite: Ships Monday.");
        SlackMessage closed = slack.updates.get(new MessageRef("D-U1", "1700000000.000100"));
        assertThat(closed.text()).contains("You wrote the answer");
        assertThat(closed.blocks()).noneMatch(ActionsBlock.class::isInstance);
    }

    @Test
    void approveFromTheDmRecordsItAndClosesTheDm() {
        slack.member(org.member("U1"));
        openReviews.add(org.request);

        slackUi.onApproveButton(press("U1"));

        assertThat(decisions).containsExactly("approve");
        assertThat(slack.modals).isEmpty();
        assertThat(slack.updates.get(new MessageRef("D-U1", "1700000000.000100")).text()).contains("Approved");
    }

    @Test
    void reviewOnAToolReviewOpensTheModalAndSubmittingItRecordsOneDecision() {   // ADR-0025 §8d, AC25
        slack.member(org.member("U1"));
        openReviews.add(org.request);
        toolReview = true;

        slackUi.onReviewButton(press("U1"));
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.TOOL_REVIEW_CALLBACK);
        assertThat(json(modal)).contains("A security issue is open (#42).").contains("Card numbers logged");

        Map<String, String> errors = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.TOOL_REVIEW_CALLBACK, modal.getPrivateMetadata(), Map.of(
                        "group:g1", "withhold", "claim:" + TOOL_CLAIM, "rewrite", "text:" + TOOL_CLAIM, " Not yet. ")));

        assertThat(errors).isEmpty();
        assertThat(decisions).containsExactly("claims: {g1=withhold} [" + TOOL_CLAIM + ":rewrite:Not yet.]");
        assertThat(slack.updates.get(new MessageRef("D-U1", "1700000000.000100")).text()).contains("decided");
    }

    @Test
    void aToolReviewSubmissionNeedsTextExactlyForRewrite() {
        slack.member(org.member("U1"));
        openReviews.add(org.request);
        String metadata = org.request + "|D-U1|1700000000.000100";

        Map<String, String> noText = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.TOOL_REVIEW_CALLBACK, metadata, Map.of("claim:" + TOOL_CLAIM, "rewrite")));
        Map<String, String> textWithoutRewrite = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.TOOL_REVIEW_CALLBACK, metadata, Map.of("claim:" + TOOL_CLAIM, "approve",
                        "text:" + TOOL_CLAIM, "Mine.")));
        Map<String, String> nothing = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.TOOL_REVIEW_CALLBACK, metadata, Map.of()));

        assertThat(noText).containsKey("text:" + TOOL_CLAIM);
        assertThat(textWithoutRewrite).containsKey("text:" + TOOL_CLAIM);
        assertThat(nothing).isNotEmpty();
        assertThat(decisions).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    @Test
    void aToolReviewThatIsNotYoursOrNoLongerOpenRecordsNothing() {   // AC27
        org.otherUser("dana@acme.test");
        slack.member(org.member("U1"));
        slack.member(new SlackUser("U2", org.workspace, Optional.of("dana@acme.test"), false, false, false));
        toolReview = true;
        String metadata = org.request + "|D-U1|1700000000.000100";
        Map<String, String> approve = Map.of("group:g1", "approve");

        Map<String, String> notOpen = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.TOOL_REVIEW_CALLBACK, metadata, approve));
        openReviews.add(org.request);
        Map<String, String> notYours = slackUi.onToolReviewSubmitted(new ModalSubmission(org.workspace, "U2",
                SlackViews.TOOL_REVIEW_CALLBACK, metadata, approve));
        slackUi.onReviewButton(press("U2"));

        assertThat(notOpen.values()).containsExactly(SlackInteractions.REVIEW_NO_LONGER_OPEN);
        assertThat(notYours.values()).containsExactly(SlackInteractions.REVIEW_NO_LONGER_OPEN);
        assertThat(json(slack.modals.getFirst())).contains(SlackInteractions.REVIEW_NO_LONGER_OPEN)
                .doesNotContain("Card numbers");
        assertThat(decisions).isEmpty();
    }

    @Test
    void approveAllAndWithholdAllOnAToolReviewRecordItAndCloseTheDm() {   // ADR-0025 §5
        slack.member(org.member("U1"));
        openReviews.add(org.request);

        slackUi.onDecideAllButton(press("U1"), "approve");

        assertThat(decisions).containsExactly("all: approve");
        assertThat(slack.modals).isEmpty();
        assertThat(slack.updates.get(new MessageRef("D-U1", "1700000000.000100")).text()).contains("Approved");

        slackUi.onDecideAllButton(press("U1"), "withhold");
        assertThat(decisions).containsExactly("all: approve", "all: withhold");
        assertThat(slack.updates.get(new MessageRef("D-U1", "1700000000.000100")).text()).contains("Withheld");
    }

    @Test
    void decidingAllOfAToolReviewThatIsNotYoursOrNotOpenRecordsNothing() {
        org.otherUser("dana@acme.test");
        slack.member(org.member("U1"));
        slack.member(new SlackUser("U2", org.workspace, Optional.of("dana@acme.test"), false, false, false));

        slackUi.onDecideAllButton(press("U1"), "approve");    // not open
        openReviews.add(org.request);
        slackUi.onDecideAllButton(press("U2"), "approve");    // someone else's

        assertThat(slack.modals).hasSize(2).allSatisfy(modal ->
                assertThat(json(modal)).contains(SlackInteractions.REVIEW_NO_LONGER_OPEN));
        assertThat(decisions).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    @Test
    void aReviewThatIsNoLongerOpenSaysSoAndRecordsNothing() {
        slack.member(org.member("U1"));

        slackUi.onReviewButton(press("U1"));
        slackUi.onApproveButton(press("U1"));
        Map<String, String> errors = slackUi.onReviewSubmitted(new ModalSubmission(org.workspace, "U1",
                SlackViews.REVIEW_CALLBACK, org.request + "|D-U1|1700000000.000100", Map.of(SlackViews.REWRITE, "Late.")));

        assertThat(slack.modals).hasSize(2).allSatisfy(modal ->
                assertThat(json(modal)).contains(SlackInteractions.REVIEW_NO_LONGER_OPEN));
        assertThat(errors).containsEntry(SlackViews.REWRITE, SlackInteractions.REVIEW_NO_LONGER_OPEN);
        assertThat(decisions).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    @Test
    void someoneElseCannotDecideAnotherPersonsReview() {
        org.otherUser("dana@acme.test");
        slack.member(new SlackUser("U2", org.workspace, Optional.of("dana@acme.test"), false, false, false));
        openReviews.add(org.request);

        slackUi.onApproveButton(press("U2"));
        slackUi.onReviewSubmitted(new ModalSubmission(org.workspace, "U2", SlackViews.REVIEW_CALLBACK,
                org.request + "|D-U1|1700000000.000100", Map.of(SlackViews.REWRITE, "Hijacked.")));

        assertThat(decisions).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    @Test
    void anEmptyRewriteIsAFieldError() {
        slack.member(org.member("U1"));
        openReviews.add(org.request);

        assertThat(slackUi.onReviewSubmitted(new ModalSubmission(org.workspace, "U1", SlackViews.REVIEW_CALLBACK,
                org.request + "|D-U1|1700000000.000100", Map.of(SlackViews.REWRITE, "  ")))).containsKey(SlackViews.REWRITE);
        assertThat(decisions).isEmpty();
    }

    // ------------------------------------------------------------------ hybrid drafts (ADR-0023)

    @Test
    void editOpensTheAnswerModalWithTheDraftAndSubmittingRecordsTheAnswer() {
        slack.member(org.member("U1"));
        org.drafted("The checkout UI is done.", true);
        open.add(org.request);

        slackUi.onEditButton(press("U1"));
        View modal = slack.modals.getFirst();
        assertThat(modal.getCallbackId()).isEqualTo(SlackViews.ANSWER_CALLBACK);
        assertThat(json(modal)).contains("\"initial_value\":\"The checkout UI is done.\"");

        assertThat(slackUi.onReplySubmitted(new ModalSubmission(org.workspace, "U1", SlackViews.ANSWER_CALLBACK,
                modal.getPrivateMetadata(), Map.of(SlackViews.ANSWER, "Done; retest Thursday.")))).isEmpty();
        assertThat(answers).containsExactly(new Answered(new UserId(org.user), org.request, "Done; retest Thursday.", false));
        assertThat(slack.updates.get(new MessageRef("D-U1", "1700000000.000100")).blocks())
                .noneMatch(ActionsBlock.class::isInstance);
    }

    @Test
    void approvingADraftFromTheDmRecordsItAndClosesTheDm() {
        slack.member(org.member("U1"));
        org.drafted("The checkout UI is done.", true);
        openReviews.add(org.request);   // the fake's approve accepts open requests, as HumanTaskService does

        slackUi.onApproveDraftButton(press("U1"));

        assertThat(decisions).containsExactly("approve");
        assertThat(slack.modals).isEmpty();
        SlackMessage closed = slack.updates.get(new MessageRef("D-U1", "1700000000.000100"));
        assertThat(closed.text()).contains("Approved");
        assertThat(closed.blocks()).noneMatch(ActionsBlock.class::isInstance);
    }

    @Test
    void aDraftThatIsNoLongerOpenCannotBeEditedOrApproved() {
        slack.member(org.member("U1"));
        org.drafted("The checkout UI is done.", true);

        slackUi.onEditButton(press("U1"));
        slackUi.onApproveDraftButton(press("U1"));

        assertThat(slack.modals).hasSize(2).allSatisfy(modal ->
                assertThat(json(modal)).contains(SlackInteractions.NO_LONGER_OPEN));
        assertThat(decisions).isEmpty();
        assertThat(slack.updates).isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    private AskCommand command(String text) {
        return new AskCommand(org.workspace, "U1", COMMAND_CHANNEL, text, "trigger-1");
    }

    private ButtonPress press(String slackUser) {
        return new ButtonPress(org.workspace, slackUser, org.request.toString(), "trigger-2", "D-U1", "1700000000.000100");
    }

    private ModalSubmission answerSubmission(String team, String slackUser, String text) {
        return new ModalSubmission(team, slackUser, SlackViews.ANSWER_CALLBACK,
                org.request + "|D-U1|1700000000.000100", Map.of(SlackViews.ANSWER, text));
    }

    private static List<String> blockIds(View view) {
        return view.getBlocks().stream().filter(InputBlock.class::isInstance)
                .map(block -> ((InputBlock) block).getBlockId()).toList();
    }

    private static String json(View view) {
        return GsonFactory.createSnakeCase().toJson(view).replace("\\u003c", "<").replace("\\u003e", ">")
                .replace("\\u0026", "&").replace("\\u0027", "'").replace("\\u003d", "=");
    }
}
