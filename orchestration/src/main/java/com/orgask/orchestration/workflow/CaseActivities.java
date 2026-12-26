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

    /** An agent node's answer; never holds. Kept for tasks started before ADR-0025: tool-based claims are withheld. */
    TaskOutcome answerWithAgent(TaskInput input);
    /**
     * An agent node's answer (ADR-0025 §4): it goes up at once, or, when claims cite tool data, it is stored as a
     * draft with a {@code tool_data} hold and a review request for the holder whose token fetched the data.
     */
    AggregateResult answerWithAgentForReview(TaskInput input);

    /**
     * A hybrid node's agent drafts the answer, then the holder's request is created (ADR-0023 §1): to approve the
     * draft at L2 and above, or to answer with it as notes at L1; a plain question if the agent couldn't draft.
     * Returns the request's id.
     */
    UUID draftWithAgent(TaskInput input);

    /** Stores a person's answer; returns null if the answer is not valid (any more) for this task. */
    TaskOutcome recordHumanAnswer(TaskInput input, HumanAnswer answer);

    /**
     * After a missed SLA: remind the same person first, then ask the holder of the parent node. Works for both
     * questions and reviews: the next request has the kind of the one that was missed.
     */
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

    /** Aggregates the children's answers; never holds. Kept for cases started before ADR-0022. */
    TaskOutcome aggregate(TaskInput input);

    /**
     * Aggregates, then checks the task's hold policy (ADR-0022): the answer either goes up, or is stored as a draft
     * with a hold and a review request for the node's holder.
     */
    AggregateResult aggregateForReview(TaskInput input);

    /**
     * Records a reviewer's decision and sends up what it produces. Returns null if the decision isn't valid (any
     * more): not the recipient of an open review request, or the hold already ended.
     */
    TaskOutcome decideHold(TaskInput input, ReviewDecision decision);

    /** The hold's window ended without a decision: its timeout action decides what goes up. */
    TaskOutcome releaseHold(TaskInput input);

    void closeCase(UUID tenantId, UUID caseId, TaskOutcome rootOutcome);

    void failCase(UUID tenantId, UUID caseId, String reason);

    /** Tells the asker how a closed case ended, where they asked (FR-B13). Does nothing for cases asked via the API. */
    void notifyAsker(UUID tenantId, UUID caseId);
}
