package com.orgask.orchestration.notify;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Logs notices; people find their tasks in the inbox API. Replaced by the Slack adapter. */
public final class LoggingHumanTaskNotifier implements HumanTaskNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoggingHumanTaskNotifier.class);

    @Override
    public void notify(HumanTaskNotice notice) {
        log.info("{} for user {}: request {} at node '{}' in case {}, due {}",
                (notice.reminder() ? "Reminder: " : "New ") + (notice.review() ? "review" : "question"), notice.recipientUserId(), notice.requestId(),
                notice.nodeTitle(), notice.caseId(), notice.dueAt());
    }
}
