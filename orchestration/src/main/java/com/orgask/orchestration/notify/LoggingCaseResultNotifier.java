package com.orgask.orchestration.notify;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Logs results (ids only); used when no chat channel is configured. */
public final class LoggingCaseResultNotifier implements CaseResultNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoggingCaseResultNotifier.class);

    @Override
    public void notify(CaseResultNotice notice) {
        log.info("Case {} for user {} ended: {}", notice.caseId(), notice.askerUserId(), notice.status());
    }
}
