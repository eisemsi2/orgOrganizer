package com.orgask.orchestration.workflow;

import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.hold.HoldEffect;
import com.orgask.orchestration.hold.HoldEvent;
import com.orgask.orchestration.hold.HoldMachine;
import com.orgask.orchestration.hold.HoldState;
import com.orgask.orchestration.hold.TimeoutAction;
import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.CancellationScope;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Promise;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class TaskWorkflowImpl implements TaskWorkflow {

    private final CaseActivities activities = Workflow.newActivityStub(CaseActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(30))
                    .setRetryOptions(Retries.DEFAULT)
                    .build());

    /**
     * Activities that may call a model or tools (routing, agents, aggregation): longer than a model call may take
     * ({@code orgask.llm.timeout}), same retries. Only the timeout differs, which replay does not compare.
     */
    private final CaseActivities modelActivities = Workflow.newActivityStub(CaseActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(Retries.DEFAULT)
                    .build());

    private final List<HumanAnswer> answers = new ArrayList<>();
    private final List<ReviewDecision> decisions = new ArrayList<>();

    @Override
    public TaskOutcome run(TaskInput input) {
        RouteResult route = modelActivities.route(input);
        return switch (route.action()) {
            case RouteResult.DELEGATE -> delegate(input, route);
            case RouteResult.ASK_HUMAN -> askHuman(input, route.requestId(), route.slaMillis());
            case RouteResult.DRAFT_FOR_HUMAN -> askHuman(input, modelActivities.draftWithAgent(input), route.slaMillis());
            case RouteResult.ANSWER_WITH_AGENT -> answerWithAgent(input);
            case RouteResult.DECLINE -> activities.decline(input, route.reason());
            default -> throw new IllegalStateException("unknown routing action " + route.action());
        };
    }

    /**
     * Tasks that answered before ADR-0025 replay their recorded {@code answerWithAgent}; new ones may hold tool-based
     * claims for the holder, reviewed the same way as an aggregation hold.
     */
    private TaskOutcome answerWithAgent(TaskInput input) {
        if (Workflow.getVersion("tool-holds", Workflow.DEFAULT_VERSION, 1) == Workflow.DEFAULT_VERSION) {
            return modelActivities.answerWithAgent(input);
        }
        AggregateResult answered = modelActivities.answerWithAgentForReview(input);
        return answered.submitted() != null ? answered.submitted() : review(input, answered);
    }

    @Override
    public void answer(HumanAnswer answer) {
        answers.add(answer);
    }

    @Override
    public void decide(ReviewDecision decision) {
        decisions.add(decision);
    }

    private TaskOutcome askHuman(TaskInput input, UUID requestId, long slaMillis) {
        notifyHuman(input, requestId, false);
        long sla = slaMillis;
        int attempt = 0;
        while (true) {
            Duration wait = Duration.ofMillis(Math.min(sla, millisUntil(input.deadlineEpochMillis())));
            Workflow.await(wait, () -> !answers.isEmpty());
            while (!answers.isEmpty()) {
                TaskOutcome outcome = activities.recordHumanAnswer(input, answers.removeFirst());
                if (outcome != null) {
                    return outcome;
                }
            }
            if (millisUntil(input.deadlineEpochMillis()) <= 0) {
                return activities.timeOut(input);
            }
            Escalation escalation = activities.escalate(input, attempt++);
            if (escalation.requestId() == null) {
                // Nobody else to ask: wait for any late answer until the deadline.
                Workflow.await(Duration.ofMillis(millisUntil(input.deadlineEpochMillis())), () -> !answers.isEmpty());
                if (answers.isEmpty()) {
                    return activities.timeOut(input);
                }
                continue;
            }
            notifyHuman(input, escalation.requestId(), escalation.reminder());
            sla = escalation.slaMillis();
        }
    }

    /**
     * Delivery is best effort (ADR-0020): a notice that still fails after its retries is logged, and the person can
     * still answer from the inbox; the next reminder is another delivery attempt. Catching the failure records no
     * extra workflow step when nothing fails, so existing histories replay unchanged without a version check.
     */
    private void notifyHuman(TaskInput input, UUID requestId, boolean reminder) {
        try {
            activities.notifyHuman(input.tenantId(), requestId, reminder);
        } catch (ActivityFailure failure) {
            Workflow.getLogger(TaskWorkflowImpl.class)
                    .warn("Could not notify request {}; still waiting for an answer", requestId, failure);
        }
    }

    private TaskOutcome delegate(TaskInput input, RouteResult route) {
        // The route activity gives the children less time when this node may hold its answer for review (ADR-0022
        // §4). A route recorded before that has no deadline: those cases keep the old one, so they replay unchanged.
        long childDeadline = route.childDeadlineEpochMillis() != null
                ? route.childDeadlineEpochMillis()
                : input.childDeadlineEpochMillis();
        List<UUID> childPath = new ArrayList<>(input.path());
        childPath.add(route.assigneeNode());

        List<Promise<TaskOutcome>> results = new ArrayList<>();
        CancellationScope children = Workflow.newCancellationScope(() -> {
            for (UUID childTaskId : route.childTaskIds()) {
                TaskWorkflow child = Workflow.newChildWorkflowStub(TaskWorkflow.class, ChildWorkflowOptions.newBuilder()
                        .setWorkflowId(WorkflowIds.forTask(childTaskId))
                        .build());
                TaskInput childInput = new TaskInput(input.tenantId(), input.caseId(), childTaskId, input.depth() + 1,
                        input.limits(), childDeadline, childPath);
                results.add(Async.function(child::run, childInput));
            }
        });
        children.run();

        Workflow.await(Duration.ofMillis(Math.max(0, millisUntil(input.deadlineEpochMillis()))),
                () -> results.stream().allMatch(Promise::isCompleted));

        List<UUID> timedOut = new ArrayList<>();
        List<UUID> failed = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            Promise<TaskOutcome> result = results.get(i);
            if (!result.isCompleted()) {
                timedOut.add(route.childTaskIds().get(i));
            } else if (result.getFailure() != null) {
                Workflow.getLogger(TaskWorkflowImpl.class).warn("Delegated task failed", result.getFailure());
                failed.add(route.childTaskIds().get(i));
            }
        }
        if (!timedOut.isEmpty()) {
            children.cancel();
            activities.closeUnfinished(input.tenantId(), timedOut, "timed_out");
        }
        if (!failed.isEmpty()) {
            activities.closeUnfinished(input.tenantId(), failed, "cancelled");
        }
        // Cases that aggregated before holds existed replay their recorded Aggregate; new ones may hold (ADR-0022).
        if (Workflow.getVersion("aggregation-holds", Workflow.DEFAULT_VERSION, 1) == Workflow.DEFAULT_VERSION) {
            return modelActivities.aggregate(input);
        }
        AggregateResult aggregated = modelActivities.aggregateForReview(input);
        return aggregated.submitted() != null ? aggregated.submitted() : review(input, aggregated);
    }

    /**
     * Waits for a review of the held answer until the node's deadline (ADR-0022 §8). {@link HoldMachine} decides
     * every step and returns the effects; this method only runs them as activities and waits (functional core,
     * imperative shell). A decision the activity refuses leaves the hold open: the machine's transition for it is
     * dropped, which is safe because computing a transition changes nothing.
     */
    private TaskOutcome review(TaskInput input, AggregateResult held) {
        HoldMachine machine = new HoldMachine(TimeoutAction.valueOf(held.onTimeout()));
        Review review = new Review(held.requestId(), held.slaMillis());
        HoldMachine.Transition started = machine.next(HoldState.HELD, new HoldEvent.Started());
        review.state = started.state();
        perform(input, review, started.effects(), null);

        while (true) {
            long untilWindowEnds = millisUntil(input.deadlineEpochMillis());
            Duration wait = Duration.ofMillis(review.exhausted ? untilWindowEnds : Math.min(review.slaMillis, untilWindowEnds));
            Workflow.await(wait, () -> !decisions.isEmpty());
            while (!decisions.isEmpty()) {
                ReviewDecision signal = decisions.removeFirst();
                Optional<HoldDecision> decision = signal.toHoldDecision();
                if (decision.isEmpty()) {
                    continue;   // malformed; the service never sends one
                }
                HoldMachine.Transition decided = machine.next(review.state, new HoldEvent.Decided(decision.get()));
                TaskOutcome outcome = perform(input, review, decided.effects(), signal);
                if (outcome != null) {
                    return outcome;
                }
            }
            if (millisUntil(input.deadlineEpochMillis()) <= 0) {
                HoldMachine.Transition closed = machine.next(review.state, new HoldEvent.WindowClosed());
                return perform(input, review, closed.effects(), null);
            }
            HoldMachine.Transition missed = machine.next(review.state, new HoldEvent.SlaElapsed());
            review.state = missed.state();
            perform(input, review, missed.effects(), null);
        }
    }

    /** Runs a transition's effects; returns the task's outcome if one of them ended the hold. */
    private TaskOutcome perform(TaskInput input, Review review, List<HoldEffect> effects, ReviewDecision signal) {
        for (HoldEffect effect : effects) {
            switch (effect) {
                case HoldEffect.NotifyReviewer _ -> notifyHuman(input, review.requestId, false);
                case HoldEffect.Escalate _ -> {
                    Escalation escalation = activities.escalate(input, review.attempt++);
                    if (escalation.requestId() == null) {
                        review.exhausted = true;   // nobody else to ask: wait for a decision until the window ends
                    } else {
                        notifyHuman(input, escalation.requestId(), escalation.reminder());
                        review.requestId = escalation.requestId();
                        review.slaMillis = escalation.slaMillis();
                    }
                }
                case HoldEffect.RecordDecision _ -> {
                    return activities.decideHold(input, signal);
                }
                case HoldEffect.Release _ -> {
                    return activities.releaseHold(input);
                }
            }
        }
        return null;
    }

    /** Where a review stands. Workflow-local state, rebuilt identically on replay. */
    private static final class Review {
        HoldState state = HoldState.HELD;
        UUID requestId;
        long slaMillis;
        int attempt;
        boolean exhausted;

        Review(UUID requestId, long slaMillis) {
            this.requestId = requestId;
            this.slaMillis = slaMillis;
        }
    }

    private static long millisUntil(long epochMillis) {
        return Math.max(0, epochMillis - Workflow.currentTimeMillis());
    }
}
