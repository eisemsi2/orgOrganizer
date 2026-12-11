package com.orgask.orchestration.workflow;

import io.temporal.activity.ActivityInterface;
import java.util.List;
import java.util.UUID;

/**
 * All I/O of the case workflows. Every method is idempotent: Temporal retries activities, so a repeated
 * call returns what the first call stored instead of doing the work twice.
 */
@ActivityInterface
public interface CaseActivities {

    /** Routes the task, checks every delegation hop, and stores the decision with its child tasks or human request. */
    RouteResult route(TaskInput input);

    void notifyHuman(UUID tenantId, UUID requestId, boolean reminder);

    TaskOutcome answerWithAgent(TaskInput input);

    /** Stores a person's answer; returns null if the answer is not valid (any more) for this task. */
    TaskOutcome recordHumanAnswer(TaskInput input, HumanAnswer answer);

    /** After a missed SLA: remind the same person first, then ask the holder of the parent node. */
    Escalation escalate(TaskInput input, int attempt);

    TaskOutcome decline(TaskInput input, String reason);

    /** The deadline passed with no answer. */
    TaskOutcome timeOut(TaskInput input);

    /**
     * Closes delegated tasks that did not finish, and their whole subtrees.
     *
     * @param state {@code timed_out} (deadline passed) or {@code cancelled} (the task failed)
     */
    void closeUnfinished(UUID tenantId, List<UUID> taskIds, String state);

    TaskOutcome aggregate(TaskInput input);

    void closeCase(UUID tenantId, UUID caseId, TaskOutcome rootOutcome);

    void failCase(UUID tenantId, UUID caseId, String reason);

    /** Tells the asker how a closed case ended, where they asked (FR-B13). Does nothing for cases asked via the API. */
    void notifyAsker(UUID tenantId, UUID caseId);
}
