package com.orgask.orchestration;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** A scripted model for tests: answers each request with a function of it, and records every request. */
public final class FakeLlmClient implements LlmClient {

    public static final TokenUsage USAGE = new TokenUsage(100, 20, 10);

    private final List<LlmRequest> requests = new CopyOnWriteArrayList<>();
    private volatile Function<LlmRequest, Map<String, Object>> answer;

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

    public List<LlmRequest> requests() {
        return requests;
    }

    public LlmRequest lastRequest() {
        return requests.getLast();
    }
}
