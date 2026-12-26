package com.orgask.orchestration;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.LlmToolCall;
import com.orgask.llm.ToolConversation;
import com.orgask.llm.ToolTurn;
import com.orgask.llm.TokenUsage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** A scripted model for tests: answers each request with a function of it, and records every request. */
public final class FakeLlmClient implements LlmClient {

    public static final TokenUsage USAGE = new TokenUsage(100, 20, 10);

    private final List<LlmRequest> requests = new CopyOnWriteArrayList<>();
    private final List<ToolConversation> conversations = new CopyOnWriteArrayList<>();
    private volatile Function<LlmRequest, Map<String, Object>> answer;
    private volatile Function<ToolConversation, ToolTurn> toolTurn = conversation -> done();

    public FakeLlmClient(Function<LlmRequest, Map<String, Object>> answer) {
        this.answer = answer;
    }

    /** Always answers {@code json}. */
    public static FakeLlmClient answering(Map<String, Object> json) {
        return new FakeLlmClient(request -> json);
    }

    /** Always fails with {@code failure}. */
    public static FakeLlmClient failing(RuntimeException failure) {
        return new FakeLlmClient(request -> {
            throw failure;
        });
    }

    public void answer(Function<LlmRequest, Map<String, Object>> answer) {
        this.answer = answer;
    }

    @Override
    public LlmResult complete(LlmRequest request) {
        requests.add(request);
        return new LlmResult(answer.apply(request), request.model(), USAGE);
    }

    /** Scripts tool rounds (ADR-0025); by default the model asks for no tools. */
    public void toolTurns(Function<ToolConversation, ToolTurn> toolTurn) {
        this.toolTurn = toolTurn;
    }

    @Override
    public ToolTurn converse(ToolConversation conversation) {
        conversations.add(conversation);
        return toolTurn.apply(conversation);
    }

    public List<ToolConversation> conversations() {
        return conversations;
    }

    /** A tool round in which the model calls nothing more. */
    public static ToolTurn done() {
        return new ToolTurn(List.of(), "muse-spark-1.3", USAGE);
    }

    /** A tool round in which the model makes the given calls. */
    public static ToolTurn calling(LlmToolCall... calls) {
        return new ToolTurn(List.of(calls), "muse-spark-1.3", USAGE);
    }

    public List<LlmRequest> requests() {
        return requests;
    }

    public LlmRequest lastRequest() {
        return requests.getLast();
    }
}
