package com.orgask.orchestration.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.util.Timestamps;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.temporal.api.taskqueue.v1.PollerInfo;
import io.temporal.api.workflowservice.v1.DescribeNamespaceRequest;
import io.temporal.api.workflowservice.v1.DescribeNamespaceResponse;
import io.temporal.api.workflowservice.v1.DescribeTaskQueueRequest;
import io.temporal.api.workflowservice.v1.DescribeTaskQueueResponse;
import io.temporal.api.workflowservice.v1.GetSystemInfoRequest;
import io.temporal.api.workflowservice.v1.GetSystemInfoResponse;
import io.temporal.api.workflowservice.v1.WorkflowServiceGrpc;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a stub that answers the two requests, because Temporal's test server can't describe a task queue. The Docker test asks a real one. */
class WorkflowServerTest {

    private final List<Instant> lastPolls = new ArrayList<>();
    private Server server;
    private boolean starting;

    @BeforeEach
    void start() throws IOException {
        server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0)).addService(new WorkflowServiceGrpc.WorkflowServiceImplBase() {
            @Override
            public void getSystemInfo(GetSystemInfoRequest request, StreamObserver<GetSystemInfoResponse> answer) {   // the client asks this first
                answer.onNext(GetSystemInfoResponse.getDefaultInstance());
                answer.onCompleted();
            }

            @Override
            public void describeNamespace(DescribeNamespaceRequest request, StreamObserver<DescribeNamespaceResponse> answer) {
                if (request.getNamespace().equals("orgask")) {
                    answer.onNext(DescribeNamespaceResponse.getDefaultInstance());
                    answer.onCompleted();
                } else {
                    answer.onError(Status.NOT_FOUND.withDescription("Namespace is not found.").asRuntimeException());
                }
            }

            @Override
            public void describeTaskQueue(DescribeTaskQueueRequest request, StreamObserver<DescribeTaskQueueResponse> answer) {
                if (starting) {
                    answer.onError(Status.UNAVAILABLE.withDescription("Not enough hosts to serve the request").asRuntimeException());
                    return;
                }
                DescribeTaskQueueResponse.Builder response = DescribeTaskQueueResponse.newBuilder();
                if (request.getNamespace().equals("orgask") && request.getTaskQueue().getName().equals(WorkflowIds.TASK_QUEUE)) {
                    lastPolls.forEach(at -> response.addPollers(PollerInfo.newBuilder().setLastAccessTime(Timestamps.fromMillis(at.toEpochMilli()))));
                }
                answer.onNext(response.build());
                answer.onCompleted();
            }
        }).build().start();
    }

    @AfterEach
    void stop() {
        server.shutdownNow();
    }

    @Test
    void somebodyHasToWorkOnQuestions() {
        assertThat(state("orgask")).isEqualTo(WorkflowServer.State.NOBODY_WORKS);

        lastPolls.add(Instant.now().minus(Duration.ofMinutes(4)));
        assertThat(state("orgask")).as("Temporal remembers it for five minutes, but it has stopped").isEqualTo(WorkflowServer.State.NOBODY_WORKS);

        lastPolls.add(Instant.now().minus(Duration.ofSeconds(70)));
        assertThat(state("orgask")).as("a worker asks again about once a minute").isEqualTo(WorkflowServer.State.WORKING);
    }

    /** Seen for about 45 seconds after {@code docker compose down} and {@code up}: Temporal looks for the containers it had before. */
    @Test
    void afterAStartItIsThereButCannotAnswerYet() {
        starting = true;
        assertThat(state("orgask")).isEqualTo(WorkflowServer.State.STARTING);
    }

    @Test
    void theNamespaceHasToBeThere() {
        assertThat(state("default")).isEqualTo(WorkflowServer.State.NO_NAMESPACE);
    }

    @Test
    void theServerHasToBeThere() {
        int port = server.getPort();
        server.shutdownNow();
        assertThat(WorkflowServer.state("127.0.0.1:" + port, "orgask")).isEqualTo(WorkflowServer.State.UNREACHABLE);
    }

    private WorkflowServer.State state(String namespace) {
        return WorkflowServer.state("127.0.0.1:" + server.getPort(), namespace);
    }
}
