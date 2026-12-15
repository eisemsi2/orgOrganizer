package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.orchestration.notify.CaseResultNotice;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.persistence.TenantTransactions;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Replies in the asker's DM thread with the outcome and the final answer (FR-B13, ADR-0020). It posts only to a DM
 * (Slack DM ids start with {@code D}) of the configured workspace, whatever the stored reference says: case content
 * never goes to a shared channel. Once posted, {@code answer_ts} is recorded so a retried activity doesn't repeat it.
 */
public final class SlackCaseResultNotifier implements CaseResultNotifier {

    private static final Logger log = LoggerFactory.getLogger(SlackCaseResultNotifier.class);

    private final TenantTransactions transactions;
    private final SlackApi slack;
    private final String workspaceId;

    public SlackCaseResultNotifier(TenantTransactions transactions, SlackApi slack, String workspaceId) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.slack = Objects.requireNonNull(slack, "slack");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
    }

    @Override
    public void notify(CaseResultNotice notice) {
        Map<String, String> ref = notice.channelRef();
        if (!"slack".equals(ref.get("provider"))) {
            return;
        }
        String channel = ref.get("channel");
        String thread = ref.get("ts");
        if (!workspaceId.equals(ref.get("team")) || channel == null || !channel.startsWith("D") || thread == null) {
            log.warn("Not posting the result of case {}: its channel reference is not a DM in this workspace",
                    notice.caseId());
            return;
        }
        if (ref.containsKey("answer_ts")) {
            return;
        }
        try {
            MessageRef posted = slack.post(channel, SlackMessages.result(notice.status(), notice.readableAnswer()),
                    Optional.of(thread));
            transactions.runInTenant(new TenantId(notice.tenantId()), tx -> tx.sql(
                            "update cases set channel_ref = channel_ref || jsonb_build_object('answer_ts', ?::text) where id = ?")
                    .params(posted.ts(), notice.caseId())
                    .update());
        } catch (SlackException e) {
            if (e.retryable()) {
                throw e;
            }
            log.warn("Slack could not deliver the result of case {} ({})", notice.caseId(), e.getMessage());
        }
    }
}
