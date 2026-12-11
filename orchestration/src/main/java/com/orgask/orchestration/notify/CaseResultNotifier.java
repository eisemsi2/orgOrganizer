package com.orgask.orchestration.notify;

/**
 * Tells the asker how their case ended, where they asked (FR-B13): for Slack, in their DM thread. Called only for
 * cases with a {@code channel_ref}; cases asked through the API are read through the API. Delivery is at least once.
 */
public interface CaseResultNotifier {

    void notify(CaseResultNotice notice);
}
