package com.orgask.channel.slack;

import static com.orgask.channel.slack.SlackText.MAX_SECTION;
import static com.orgask.channel.slack.SlackText.escape;

import com.orgask.channel.slack.SlackInputs.AskCommand;
import com.orgask.channel.slack.SlackInputs.ButtonPress;
import com.orgask.channel.slack.SlackInputs.ModalSubmission;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.graph.GraphNode;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.orchestration.ClaimAction;
import com.orgask.orchestration.ConflictException;
import com.orgask.orchestration.NotFoundException;
import com.orgask.orchestration.ReviewView;
import com.orgask.persistence.TenantTransactions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What happens when someone uses OrgAsk in Slack (ADR-0020): {@code /orgask}, the node picker, and the Answer and
 * Decline modals. Every entry point first checks the workspace and links the Slack member to an active OrgAsk user;
 * the services it calls enforce who may ask and answer. Case content is posted only to the person's DM.
 */
public final class SlackInteractions {

    /** Shown when a request was answered, expired or escalated before the person acted. */
    public static final String NO_LONGER_OPEN = "This question is no longer open.";
    /** Shown when a review was decided, released at its deadline, or escalated before the person acted. */
    public static final String REVIEW_NO_LONGER_OPEN = "This review is no longer open.";

    /** A tool review modal always has group g1 (ADR-0025 §8a): where errors not about one statement are shown. */
    private static final String FIRST_GROUP = "group:g1";

    static final String HELP = "Ask a question at your node: `/orgask <your question>`";
    static final String NOT_SET_UP =
            "You are not set up in OrgAsk. Ask your admin to add you with the email you use in Slack.";
    static final String NO_COMPANY = "OrgAsk doesn't know your company yet. Whoever runs it has to load your org first.";
    static final String NO_NODE = "You don't hold a node in OrgAsk, so there's nowhere to ask from yet.";
    static final String TOO_LONG = "Slack questions and answers are limited to " + MAX_SECTION + " characters.";
    static final String SLACK_TROUBLE = "OrgAsk couldn't reach Slack just now. Please try again.";

    private static final Logger log = LoggerFactory.getLogger(SlackInteractions.class);

    /** Asks a question (the app passes {@code CaseService}). */
    public interface Asking {
        /** @param within the case timeout the asker chose; empty means the tenant's default */
        UUID ask(TenantId tenant, UserId asker, UUID node, String question, Optional<Duration> within,
                Map<String, String> channelRef);

        /** How long a case runs when the asker doesn't choose (the tenant's default, ADR-0022 §6). */
        Duration defaultTimeout(TenantId tenant);
    }

    /** Answers a request (the app passes {@code HumanTaskService}). */
    public interface Answering {
        boolean isOpen(TenantId tenant, UserId user, UUID requestId);

        void answer(TenantId tenant, UserId user, UUID requestId, String text, boolean declined);
    }

    /**
     * Decides held answers (ADR-0022) and approves hybrid nodes' drafts (ADR-0023); the app passes
     * {@code HumanTaskService}, whose {@code approve} handles both.
     */
    public interface Reviewing {
        ReviewView review(TenantId tenant, UserId user, UUID requestId);

        void approve(TenantId tenant, UserId user, UUID requestId);

        void rewrite(TenantId tenant, UserId user, UUID requestId, String text);

        void decideAllClaims(TenantId tenant, UserId user, UUID requestId, String action);

        void decideClaims(TenantId tenant, UserId user, UUID requestId, Map<String, String> groups,
                List<ClaimAction> claims);
    }

    private final WorkspaceTenants tenants;
    private final SlackIdentities identities;
    private final SlackApi slack;
    private final TenantTransactions transactions;
    private final OrgGraphQueries graph;
    private final Asking asking;
    private final Answering answering;
    private final Reviewing reviewing;

    public SlackInteractions(WorkspaceTenants tenants, SlackIdentities identities, SlackApi slack,
            TenantTransactions transactions, OrgGraphQueries graph, Asking asking, Answering answering,
            Reviewing reviewing) {
        this.tenants = Objects.requireNonNull(tenants, "tenants");
        this.identities = Objects.requireNonNull(identities, "identities");
        this.slack = Objects.requireNonNull(slack, "slack");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.graph = Objects.requireNonNull(graph, "graph");
        this.asking = Objects.requireNonNull(asking, "asking");
        this.answering = Objects.requireNonNull(answering, "answering");
        this.reviewing = Objects.requireNonNull(reviewing, "reviewing");
    }

    // ------------------------------------------------------------------ asking

    /** {@code /orgask}: the reply visible only to the person, if any (a modal may have opened instead). */
    public Optional<String> onAsk(AskCommand command) {
        Optional<TenantId> tenant = tenants.tenantFor(command.teamId());
        if (tenant.isEmpty()) {
            return tenants.serves(command.teamId()) ? Optional.of(NO_COMPANY) : Optional.empty();
        }
        String question = command.text().strip();
        if (question.isEmpty()) {
            return Optional.of(HELP);
        }
        if (question.length() > MAX_SECTION) {
            return Optional.of(TOO_LONG);
        }
        try {
            Optional<UserId> user = identities.user(tenant.get(), command.userId());
            if (user.isEmpty()) {
                return Optional.of(NOT_SET_UP);
            }
            List<GraphNode> nodes = heldNodes(tenant.get(), user.get());
            if (nodes.isEmpty()) {
                return Optional.of(NO_NODE);
            }
            // Always a modal, so the asker can choose "Answer within" (ADR-0022 §6).
            slack.openModal(command.triggerId(), SlackViews.ask(nodes, question, asking.defaultTimeout(tenant.get())));
            return Optional.empty();
        } catch (SlackException e) {
            log.warn("Slack call failed for /orgask ({})", e.getMessage());
            return Optional.of(SLACK_TROUBLE);
        }
    }

    /** The node picker was submitted: field errors by block id, empty when the question was asked. */
    public Map<String, String> onAskSubmitted(ModalSubmission submission) {
        Optional<TenantId> tenant = tenants.tenantFor(submission.teamId());
        if (tenant.isEmpty()) {
            return Map.of();
        }
        Optional<UserId> user = identities.user(tenant.get(), submission.userId());
        if (user.isEmpty()) {
            return Map.of(SlackViews.NODE, NOT_SET_UP);
        }
        Optional<String> question = submission.value(SlackViews.QUESTION);
        if (question.isEmpty()) {
            return Map.of(SlackViews.QUESTION, "Write a question.");
        }
        if (question.get().length() > MAX_SECTION) {
            return Map.of(SlackViews.QUESTION, TOO_LONG);
        }
        // The picked node, or the only one, named in the metadata. Either way it must still be one they hold.
        boolean picked = submission.value(SlackViews.NODE).isPresent();
        Optional<GraphNode> node = submission.value(SlackViews.NODE)
                .or(() -> Optional.ofNullable(submission.privateMetadata()).filter(m -> !m.isBlank()))
                .flatMap(SlackInteractions::uuid)
                .flatMap(id -> heldNodes(tenant.get(), user.get()).stream().filter(n -> n.id().equals(id)).findFirst());
        if (node.isEmpty()) {
            return Map.of(picked ? SlackViews.NODE : SlackViews.QUESTION, "You can only ask at a node you hold.");
        }
        Optional<String> withinValue = submission.value(SlackViews.WITHIN);
        Optional<Duration> within = withinValue.flatMap(SlackInteractions::duration)
                .filter(SlackViews.WITHIN_CHOICES::contains);
        if (withinValue.isPresent() && within.isEmpty()) {
            return Map.of(SlackViews.WITHIN, "Choose one of the listed times.");
        }
        Asked asked = askAt(tenant.get(), user.get(), submission.teamId(), submission.userId(), node.get(),
                question.get(), within);
        // On the question: a modal for one node has no node field, and Slack refuses errors for missing blocks.
        return asked.ok() ? Map.of() : Map.of(SlackViews.QUESTION, asked.message());
    }

    private record Asked(boolean ok, String message) {}

    /** Posts the question to the asker's DM first: that message's thread is where the answer will arrive. */
    private Asked askAt(TenantId tenant, UserId user, String teamId, String slackUserId, GraphNode node, String question,
            Optional<Duration> within) {
        String dm = slack.openDm(slackUserId);
        MessageRef posted = slack.post(dm, SlackMessages.asked(node.title(), question), Optional.empty());
        try {
            asking.ask(tenant, user, node.id(), question, within,
                    Map.of("provider", "slack", "team", teamId, "channel", dm, "ts", posted.ts()));
            return new Asked(true, "Asked at *" + escape(node.title()) + "*. I'll DM you the answer.");
        } catch (NotFoundException | ConflictException | IllegalArgumentException e) {
            slack.update(posted, SlackMessages.askFailed(node.title(), question, e.getMessage()));
            return new Asked(false, "Could not ask at *" + escape(node.title()) + "*: " + escape(e.getMessage()));
        }
    }

    private List<GraphNode> heldNodes(TenantId tenant, UserId user) {
        return transactions.inTenant(tenant, tx -> graph.heldNodes(tx, user.value()));
    }

    // ------------------------------------------------------------------ answering

    /** Answer or Decline was pressed on a question DM: opens the matching modal. */
    public void onButton(ButtonPress press, boolean decline) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<UserId> user = identities.user(tenant.get(), press.userId());
        if (user.isEmpty() || !answering.isOpen(tenant.get(), user.get(), request.get())) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen());
            return;
        }
        Optional<Question> question = question(tenant.get(), request.get());
        if (question.isEmpty()) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen());
            return;
        }
        String metadata = request.get() + "|" + press.channelId() + "|" + press.messageTs();
        slack.openModal(press.triggerId(), decline
                ? SlackViews.decline(metadata, question.get().nodeTitle(), question.get().text())
                : SlackViews.answer(metadata, question.get().nodeTitle(), question.get().text()));
    }

    /**
     * Edit was pressed on a draft DM (ADR-0023): opens the answer modal prefilled with the draft. Submitting it is an
     * answer like any other; the service records it as the person's edit of the draft.
     */
    public void onEditButton(ButtonPress press) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<UserId> user = identities.user(tenant.get(), press.userId());
        Optional<Question> question = question(tenant.get(), request.get());
        Optional<String> draft = draftToApprove(tenant.get(), request.get());
        if (user.isEmpty() || !answering.isOpen(tenant.get(), user.get(), request.get()) || question.isEmpty()
                || draft.isEmpty()) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen());
            return;
        }
        String metadata = request.get() + "|" + press.channelId() + "|" + press.messageTs();
        slack.openModal(press.triggerId(),
                SlackViews.edit(metadata, question.get().nodeTitle(), question.get().text(), draft.get()));
    }

    /** Approve was pressed, and confirmed, on a draft DM (ADR-0023): the draft goes up as it is. */
    public void onApproveDraftButton(ButtonPress press) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<UserId> user = identities.user(tenant.get(), press.userId());
        try {
            if (user.isEmpty()) {
                throw new NotFoundException("no request " + request.get());
            }
            reviewing.approve(tenant.get(), user.get(), request.get());
        } catch (NotFoundException | ConflictException e) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen());
            return;
        }
        closeDm(tenant.get(), request.get(), press.channelId(), press.messageTs(), "Approved: the draft goes up as it is",
                false);
    }

    /** The draft an {@code approve_draft} request carries. The caller checks the request is open and the user's. */
    private Optional<String> draftToApprove(TenantId tenant, UUID request) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select d.answer from hitl_requests h join responses d on d.id = h.draft_response_id
                        where h.id = ? and h.kind = 'approve_draft'""")
                .param(request)
                .query(String.class)
                .optional());
    }

    /** An answer or decline modal was submitted: field errors by block id, empty when it was recorded. */
    public Map<String, String> onReplySubmitted(ModalSubmission submission) {
        Optional<TenantId> tenant = tenants.tenantFor(submission.teamId());
        if (tenant.isEmpty()) {
            return Map.of();
        }
        boolean declined = SlackViews.DECLINE_CALLBACK.equals(submission.callbackId());
        String field = declined ? SlackViews.REASON : SlackViews.ANSWER;
        Optional<UserId> user = identities.user(tenant.get(), submission.userId());
        if (user.isEmpty()) {
            return Map.of(field, NOT_SET_UP);
        }
        Optional<String> text = submission.value(field);
        if (text.isEmpty()) {
            return Map.of(field, declined ? "Give a reason." : "Write an answer.");
        }
        if (text.get().length() > MAX_SECTION) {
            return Map.of(field, TOO_LONG);
        }
        String[] metadata = Optional.ofNullable(submission.privateMetadata()).orElse("").split("\\|", -1);
        Optional<UUID> request = uuid(metadata[0]);
        if (request.isEmpty()) {
            return Map.of(field, NO_LONGER_OPEN);
        }
        try {
            answering.answer(tenant.get(), user.get(), request.get(), text.get(), declined);
        } catch (NotFoundException | ConflictException e) {
            return Map.of(field, NO_LONGER_OPEN);
        } catch (IllegalArgumentException e) {
            return Map.of(field, e.getMessage());
        }
        if (metadata.length == 3) {
            closeDm(tenant.get(), request.get(), metadata[1], metadata[2], declined ? "Declined" : "Answered", false);
        }
        return Map.of();
    }

    /** Replaces the buttons on the question or review DM. Best effort: the answer or decision is already recorded. */
    private void closeDm(TenantId tenant, UUID request, String channel, String ts, String outcome, boolean review) {
        if (channel == null || ts == null || !channel.startsWith("D") || ts.isBlank()) {
            return;
        }
        question(tenant, request).ifPresent(question -> {
            try {
                slack.update(new MessageRef(channel, ts), review
                        ? SlackMessages.reviewHandled(question.nodeTitle(), question.text(), outcome)
                        : SlackMessages.handled(question.nodeTitle(), question.text(), outcome));
            } catch (SlackException e) {
                log.warn("Could not update the DM for request {} ({})", request, e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ reviewing (ADR-0022)

    /**
     * Review was pressed on a review DM: opens the held answer as the reviewer may see it now. The service checks
     * that the request is theirs and still open, and which claims they may view, within Slack's 3 seconds.
     */
    public void onReviewButton(ButtonPress press) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<ReviewView> review = identities.user(tenant.get(), press.userId()).flatMap(user -> {
            try {
                return Optional.of(reviewing.review(tenant.get(), user, request.get()));
            } catch (NotFoundException | ConflictException e) {
                return Optional.empty();
            }
        });
        String metadata = request.get() + "|" + press.channelId() + "|" + press.messageTs();
        slack.openModal(press.triggerId(), review.map(view -> view.perClaim()
                        ? SlackViews.toolReview(metadata, view) : SlackViews.review(metadata, view))
                .orElseGet(() -> SlackViews.noLongerOpen(REVIEW_NO_LONGER_OPEN)));
    }

    /** Approve was pressed, and confirmed, on a review DM: the held answer goes up as it is. */
    public void onApproveButton(ButtonPress press) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<UserId> user = identities.user(tenant.get(), press.userId());
        try {
            if (user.isEmpty()) {
                throw new NotFoundException("no request " + request.get());
            }
            reviewing.approve(tenant.get(), user.get(), request.get());
        } catch (NotFoundException | ConflictException e) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen(REVIEW_NO_LONGER_OPEN));
            return;
        }
        closeDm(tenant.get(), request.get(), press.channelId(), press.messageTs(), "Approved: it goes up as it is", true);
    }

    /**
     * Approve all or Withhold all was pressed, and confirmed, on a tool-data review DM (ADR-0025 §5). The service
     * checks the request is theirs, open, and holds tool data.
     *
     * @param action {@code approve} or {@code withhold}
     */
    public void onDecideAllButton(ButtonPress press, String action) {
        Optional<TenantId> tenant = tenants.tenantFor(press.teamId());
        Optional<UUID> request = Optional.ofNullable(press.value()).flatMap(SlackInteractions::uuid);
        if (tenant.isEmpty() || request.isEmpty()) {
            return;
        }
        Optional<UserId> user = identities.user(tenant.get(), press.userId());
        try {
            if (user.isEmpty()) {
                throw new NotFoundException("no request " + request.get());
            }
            reviewing.decideAllClaims(tenant.get(), user.get(), request.get(), action);
        } catch (NotFoundException | ConflictException | IllegalArgumentException e) {
            slack.openModal(press.triggerId(), SlackViews.noLongerOpen(REVIEW_NO_LONGER_OPEN));
            return;
        }
        closeDm(tenant.get(), request.get(), press.channelId(), press.messageTs(), action.equals("approve")
                ? "Approved: every statement goes up as it is" : "Withheld: none of these statements go up", true);
    }

    /**
     * The tool review modal was submitted (ADR-0025 §8d): one decision, through the same service call as REST. Field
     * errors by block id, empty when recorded. Text is used exactly for Rewrite, so a typed version is never dropped
     * or sent by mistake.
     */
    public Map<String, String> onToolReviewSubmitted(ModalSubmission submission) {
        Optional<TenantId> tenant = tenants.tenantFor(submission.teamId());
        if (tenant.isEmpty()) {
            return Map.of();
        }
        Optional<UserId> user = identities.user(tenant.get(), submission.userId());
        if (user.isEmpty()) {
            return Map.of(FIRST_GROUP, NOT_SET_UP);
        }
        Map<String, String> groups = new java.util.TreeMap<>();
        Map<UUID, String> actions = new java.util.LinkedHashMap<>();
        Map<UUID, String> texts = new java.util.LinkedHashMap<>();
        for (String block : submission.values().keySet()) {
            Optional<String> value = submission.value(block);
            if (value.isEmpty()) {
                continue;
            }
            if (block.startsWith("group:")) {
                groups.put(block.substring("group:".length()), value.get());
            } else if (block.startsWith("claim:")) {
                uuid(block.substring("claim:".length())).ifPresent(id -> actions.put(id, value.get()));
            } else if (block.startsWith("text:")) {
                uuid(block.substring("text:".length())).ifPresent(id -> texts.put(id, value.get()));
            }
        }
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        for (Map.Entry<UUID, String> text : texts.entrySet()) {
            if (!"rewrite".equals(actions.get(text.getKey()))) {
                errors.put("text:" + text.getKey(), "Choose Rewrite for this statement to send your version, or "
                        + "clear the text.");
            } else if (text.getValue().length() > MAX_SECTION) {
                errors.put("text:" + text.getKey(), TOO_LONG);
            }
        }
        actions.forEach((id, action) -> {
            if (action.equals("rewrite") && !texts.containsKey(id)) {
                errors.put("text:" + id, "Write your version, or choose another action.");
            }
        });
        if (!errors.isEmpty()) {
            return errors;
        }
        if (groups.isEmpty() && actions.isEmpty()) {
            return Map.of(FIRST_GROUP, "Choose for a group or a statement. Statements left undecided are withheld.");
        }
        String[] metadata = Optional.ofNullable(submission.privateMetadata()).orElse("").split("\\|", -1);
        Optional<UUID> request = uuid(metadata[0]);
        if (request.isEmpty()) {
            return Map.of(FIRST_GROUP, REVIEW_NO_LONGER_OPEN);
        }
        List<ClaimAction> claims = actions.entrySet().stream()
                .map(e -> new ClaimAction(e.getKey(), e.getValue(), texts.get(e.getKey()))).toList();
        try {
            reviewing.decideClaims(tenant.get(), user.get(), request.get(), groups, claims);
        } catch (NotFoundException | ConflictException e) {
            return Map.of(FIRST_GROUP, REVIEW_NO_LONGER_OPEN);
        } catch (IllegalArgumentException e) {
            return Map.of(FIRST_GROUP, e.getMessage());
        }
        if (metadata.length == 3) {
            closeDm(tenant.get(), request.get(), metadata[1], metadata[2], "You decided each statement", true);
        }
        return Map.of();
    }

    /** The review modal was submitted with the reviewer's answer: field errors by block id, empty when recorded. */
    public Map<String, String> onReviewSubmitted(ModalSubmission submission) {
        Optional<TenantId> tenant = tenants.tenantFor(submission.teamId());
        if (tenant.isEmpty()) {
            return Map.of();
        }
        Optional<UserId> user = identities.user(tenant.get(), submission.userId());
        if (user.isEmpty()) {
            return Map.of(SlackViews.REWRITE, NOT_SET_UP);
        }
        Optional<String> text = submission.value(SlackViews.REWRITE);
        if (text.isEmpty()) {
            return Map.of(SlackViews.REWRITE, "Write the answer, or close this and press Approve.");
        }
        if (text.get().length() > MAX_SECTION) {
            return Map.of(SlackViews.REWRITE, TOO_LONG);
        }
        String[] metadata = Optional.ofNullable(submission.privateMetadata()).orElse("").split("\\|", -1);
        Optional<UUID> request = uuid(metadata[0]);
        if (request.isEmpty()) {
            return Map.of(SlackViews.REWRITE, REVIEW_NO_LONGER_OPEN);
        }
        try {
            reviewing.rewrite(tenant.get(), user.get(), request.get(), text.get());
        } catch (NotFoundException | ConflictException e) {
            return Map.of(SlackViews.REWRITE, REVIEW_NO_LONGER_OPEN);
        } catch (IllegalArgumentException e) {
            return Map.of(SlackViews.REWRITE, e.getMessage());
        }
        if (metadata.length == 3) {
            closeDm(tenant.get(), request.get(), metadata[1], metadata[2], "You wrote the answer", true);
        }
        return Map.of();
    }

    private record Question(String nodeTitle, String text) {}

    private Optional<Question> question(TenantId tenant, UUID request) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select n.title, t.question
                        from hitl_requests h join tasks t on t.id = h.task_id join nodes n on n.id = t.assignee_node_id
                        where h.id = ?
                        """)
                .param(request)
                .query((rs, row) -> new Question(rs.getString("title"), rs.getString("question")))
                .optional());
    }

    private static Optional<Duration> duration(String text) {
        try {
            return Optional.of(Duration.parse(text));
        } catch (java.time.format.DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static Optional<UUID> uuid(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
