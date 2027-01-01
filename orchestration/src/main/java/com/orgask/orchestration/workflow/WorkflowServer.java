package com.orgask.orchestration.workflow;

import io.temporal.api.enums.v1.TaskQueueType;
import io.temporal.api.taskqueue.v1.PollerInfo;
import io.temporal.api.taskqueue.v1.TaskQueue;
import io.temporal.api.workflowservice.v1.DescribeNamespaceRequest;
import io.temporal.api.workflowservice.v1.DescribeTaskQueueRequest;
import io.temporal.internal.common.ProtobufTimeUtils;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import java.time.Duration;
import java.time.Instant;

/** What the setup check says about Temporal (ADR-0038). It starts nothing. */
public final class WorkflowServer {

    /** A worker asks for work about once a minute. Temporal remembers one for five minutes, also if it has stopped. */
    private static final Duration RECENTLY = Duration.ofSeconds(90);

    public enum State {
        WORKING,
        /** Everything is there, but no OrgAsk takes on questions. */
        NOBODY_WORKS,
        NO_NAMESPACE,
        /** It's there, but for up to a minute it can't say anything about questions. They wait. */
        STARTING,
        UNREACHABLE
    }

    private WorkflowServer() {}

    public static State state(String target, String namespace) {
        WorkflowServiceStubs stubs = WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder().setTarget(target)
                .setRpcTimeout(Duration.ofSeconds(5)).build());
        try {
            stubs.blockingStub().describeNamespace(DescribeNamespaceRequest.newBuilder().setNamespace(namespace).build());
            return works(stubs, namespace);
        } catch (RuntimeException e) {
            // gRPC's exception, whose type stays in the SpiceDB package (ArchitectureTest). Its message begins with the code.
            return String.valueOf(e.getMessage()).startsWith("NOT_FOUND") ? State.NO_NAMESPACE : State.UNREACHABLE;
        } finally {
            stubs.shutdownNow();
        }
    }

    private static State works(WorkflowServiceStubs stubs, String namespace) {
        DescribeTaskQueueRequest who = DescribeTaskQueueRequest.newBuilder().setNamespace(namespace).setTaskQueue(TaskQueue.newBuilder().setName(WorkflowIds.TASK_QUEUE))
                .setTaskQueueType(TaskQueueType.TASK_QUEUE_TYPE_WORKFLOW).build();
        try {
            Instant recently = Instant.now().minus(RECENTLY);
            return stubs.blockingStub().describeTaskQueue(who).getPollersList().stream().map(WorkflowServer::lastPoll).anyMatch(recently::isBefore)
                    ? State.WORKING : State.NOBODY_WORKS;
        } catch (RuntimeException e) {
            return State.STARTING;   // it has just answered the other question
        }
    }

    private static Instant lastPoll(PollerInfo poller) {
        return ProtobufTimeUtils.toJavaInstant(poller.getLastAccessTime());
    }
}
