package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.GapQueries;
import com.orgask.orchestration.Gaps;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.persistence.TenantTransactions;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sends a person their question as a Slack DM with Answer and Decline buttons (FR-C1, ADR-0020), a hybrid node's draft
 * with Approve, Edit and Decline (ADR-0023), or a held answer to review with Review and Approve buttons (ADR-0022).
 * People who can't
 * be found in Slack, and permanent Slack errors, fall back to {@code fallback}; transient errors are thrown so the
 * activity retries. Delivery is at least once: a first notice whose DM is already recorded isn't posted again, but a
 * post whose recording failed can repeat.
 */
public final class SlackHumanTaskNotifier implements HumanTaskNotifier {

    private static final Logger log = LoggerFactory.getLogger(SlackHumanTaskNotifier.class);

    private final TenantTransactions transactions;
    private final SlackIdentities identities;
    private final SlackApi slack;
    private final HumanTaskNotifier fallback;

    public SlackHumanTaskNotifier(TenantTransactions transactions, SlackIdentities identities, SlackApi slack,
            HumanTaskNotifier fallback) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.identities = Objects.requireNonNull(identities, "identities");
        this.slack = Objects.requireNonNull(slack, "slack");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
    }

    @Override
    public void notify(HumanTaskNotice notice) {
        TenantId tenant = new TenantId(notice.tenantId());
        if (!notice.reminder() && alreadyPosted(tenant, notice.requestId())) {
            return;
        }
        SlackMessage message;
        if (notice.review()) {
            Optional<ReviewSummary> summary = summary(tenant, notice.requestId());
            if (summary.isEmpty()) {
                log.info("Review request {} has no open hold any more; nothing to post", notice.requestId());
                return;
            }
            message = SlackMessages.review(notice, summary.get());
        } else {
            message = question(tenant, notice);
        }
        try {
            Optional<String> member = identities.slackUser(tenant, new UserId(notice.recipientUserId()));
            if (member.isEmpty()) {
                fallback.notify(notice);
                return;
            }
            MessageRef posted = slack.post(slack.openDm(member.get()), message, Optional.empty());
            record(tenant, notice.requestId(), posted);
        } catch (SlackException e) {
            if (e.retryable()) {
                throw e;
            }
            log.warn("Slack could not deliver request {} ({}); falling back", notice.requestId(), e.getMessage());
            fallback.notify(notice);
        }
    }

    /**
     * A question, or a hybrid node's draft to approve (ADR-0023): the draft, the notes, or why the agent couldn't
     * draft. All come from the recipient's own node's agent.
     */
    private SlackMessage question(TenantId tenant, HumanTaskNotice notice) {
        record Drafted(String kind, String draft, String couldNotDraft, Instant deadline) {}
        Drafted drafted = transactions.inTenant(tenant, tx -> tx.sql("""
                        select h.kind, d.answer as draft, d.id as draft_id, t.deadline,
                               case when h.draft_response_id is null then
                                   (select x.answer from responses x
                                    where x.task_id = h.task_id and x.status = 'draft' and x.kind = 'declined'
                                      and x.produced_by = 'hybrid'
                                    order by x.version desc limit 1)
                               end as could_not_draft
                        from hitl_requests h
                        join tasks t on t.id = h.task_id
                        left join responses d on d.id = h.draft_response_id
                        where h.id = ?""")
                .param(notice.requestId())
                .query((rs, row) -> new Drafted(rs.getString("kind"),
                        withGaps(tx, rs.getString("draft"), rs.getObject("draft_id", UUID.class)),
                        rs.getString("could_not_draft"), Optional.ofNullable(rs.getObject("deadline", OffsetDateTime.class))
                                .map(OffsetDateTime::toInstant).orElse(null)))
                .optional()
                .orElse(new Drafted("answer", null, null, null)));
        if (drafted.kind().equals("approve_draft") && drafted.draft() != null) {
            return SlackMessages.draft(notice, drafted.draft(), Optional.ofNullable(drafted.deadline()));
        }
        return SlackMessages.question(notice, Optional.ofNullable(drafted.draft()),
                Optional.ofNullable(drafted.couldNotDraft()));
    }

    /** The draft or notes as the holder reads them: the text, then what it doesn't cover (ADR-0024). */
    private static String withGaps(JdbcClient tx, String draft, UUID draftId) {
        if (draft == null) {
            return null;
        }
        return Gaps.render(GapQueries.of(tx, draftId)).map(gaps -> draft + "\n\n" + gaps).orElse(draft);
    }

    /** Counts and times of the request's open hold: what the review notice says, without any claim. */
    private Optional<ReviewSummary> summary(TenantId tenant, UUID requestId) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select cardinality(h.held_claim_ids) as held, jsonb_array_length(h.conflicts) as conflicts,
                               h.on_timeout, h.window_ends_at, 'tool_data' = any (h.triggered) as tool_data
                        from hitl_requests r join holds h on h.task_id = r.task_id
                        where r.id = ? and h.state in ('held', 'awaiting_review', 'escalated')
                        """)
                .param(requestId)
                .query((rs, row) -> new ReviewSummary(rs.getInt("held"), rs.getInt("conflicts"),
                        rs.getString("on_timeout"), rs.getObject("window_ends_at", OffsetDateTime.class).toInstant(),
                        rs.getBoolean("tool_data")))
                .optional());
    }

    private boolean alreadyPosted(TenantId tenant, UUID requestId) {
        return transactions.inTenant(tenant, tx -> tx.sql(
                        "select channel_ref is not null from hitl_requests where id = ? and channel = 'slack'")
                .param(requestId)
                .query(Boolean.class)
                .optional()
                .orElse(false));
    }

    private void record(TenantId tenant, UUID requestId, MessageRef posted) {
        transactions.runInTenant(tenant, tx -> tx.sql("""
                        update hitl_requests
                        set channel = 'slack', channel_ref = jsonb_build_object('channel', ?::text, 'ts', ?::text)
                        where id = ?
                        """)
                .params(posted.channel(), posted.ts(), requestId)
                .update());
    }
}
