package com.orgask.orchestration.notify;

/**
 * Tells a person they have a question to answer (Slack DM, Teams, email). Delivery is at least once: a
 * retried activity may notify twice.
 */
public interface HumanTaskNotifier {

    void notify(HumanTaskNotice notice);

    /**
     * A request this notifier may have delivered closed without its recipient (#17). Best effort, after the change is
     * committed: a channel that can, takes the buttons off the message and says why. Must not throw.
     */
    default void closed(RequestClosed closed) {
    }
}
