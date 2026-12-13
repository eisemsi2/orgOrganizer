package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.persistence.TenantTransactions;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends a person their question as a Slack DM with Answer and Decline buttons (FR-C1, ADR-0020). People who can't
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
        if (notice.review()) {
            // Review DMs (Approve / Write the answer) come with ADR-0022's Slack unit. Until then a question DM would
            // ask the reviewer for the wrong thing, so reviews go to the fallback.
            fallback.notify(notice);
            return;
        }
        TenantId tenant = new TenantId(notice.tenantId());
        if (!notice.reminder() && alreadyPosted(tenant, notice.requestId())) {
            return;
        }
        try {
            Optional<String> member = identities.slackUser(tenant, new UserId(notice.recipientUserId()));
            if (member.isEmpty()) {
                fallback.notify(notice);
                return;
            }
            MessageRef posted = slack.post(slack.openDm(member.get()), SlackMessages.question(notice), Optional.empty());
            record(tenant, notice.requestId(), posted);
        } catch (SlackException e) {
            if (e.retryable()) {
                throw e;
            }
            log.warn("Slack could not deliver request {} ({}); falling back", notice.requestId(), e.getMessage());
            fallback.notify(notice);
        }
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
