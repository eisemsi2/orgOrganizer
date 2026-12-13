package com.orgask.orchestration.workflow;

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

    @Override
    public TaskOutcome run(TaskInput input) {
        RouteResult route = modelActivities.route(input);
        return switch (route.action()) {
            case RouteResult.DELEGATE -> delegate(input, route);
            case RouteResult.ASK_HUMAN -> askHuman(input, route);
            case RouteResult.ANSWER_WITH_AGENT -> modelActivities.answerWithAgent(input);
            case RouteResult.DECLINE -> activities.decline(input, route.reason());
            default -> throw new IllegalStateException("unknown routing action " + route.action());
        };
    }

    @Override
    public void answer(HumanAnswer answer) {
        answers.add(answer);
    }

    private TaskOutcome askHuman(TaskInput input, RouteResult route) {
        notifyHuman(input, route.requestId(), false);
        long sla = route.slaMillis();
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
        return modelActivities.aggregate(input);
    }

    private static long millisUntil(long epochMillis) {
        return Math.max(0, epochMillis - Workflow.currentTimeMillis());
    }
}
