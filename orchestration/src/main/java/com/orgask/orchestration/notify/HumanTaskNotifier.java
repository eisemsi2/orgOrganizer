package com.orgask.orchestration.notify;

/**
 * Tells a person they have a question to answer (Slack DM, Teams, email). Delivery is at least once: a
 * retried activity may notify twice.
 */
public interface HumanTaskNotifier {

    void notify(HumanTaskNotice notice);
}
