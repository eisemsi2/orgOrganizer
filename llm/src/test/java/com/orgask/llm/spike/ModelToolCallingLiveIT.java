package com.orgask.llm.spike;

import static org.assertj.core.api.Assertions.assertThat;

import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Spike: does the model (Meta's by default) call tools over OpenAI-compatible Chat Completions, and use their results?
 * A fake local tool, so only the model key is needed. Opt-in like {@code LlmLiveIT}; skipped otherwise.
 */
@Timeout(240)
class ModelToolCallingLiveIT {

    private static ModelTools model;

    @BeforeAll
    static void connect() {
        model = ModelTools.connectOrSkip();
    }

    @AfterAll
    static void close() {
        if (model != null) {
            model.close();
        }
    }

    @Test
    void theModelCallsAToolAndAnswersFromItsResult() {
        SpikeReport report = new SpikeReport("model tools", model.apiKey);
        ChatCompletionCreateParams.Builder params = ChatCompletionCreateParams.builder()
                .model(model.model)
                .addSystemMessage("Answer only from tool results. If no tool can answer, say so.")
                .addUserMessage("Who is on call for the payments team right now?")
                .addFunctionTool(ModelTools.function("get_on_call", "Who is on call now for a team.", Map.of(
                        "type", "object",
                        "properties", Map.of("team", Map.of("type", "string", "description", "team name")),
                        "required", List.of("team"))));

        ChatCompletion first = model.client.chat().completions().create(params.build());
        ChatCompletionMessage asked = ModelTools.message(first);
        List<ChatCompletionMessageToolCall> calls = asked.toolCalls().orElse(List.of());
        report.line("model %s, round 1: finish=%s, %d tool calls", model.model,
                ModelTools.finish(first), calls.size());
        assertThat(calls).as("the model calls the tool").isNotEmpty();

        params.addMessage(asked);
        for (ChatCompletionMessageToolCall call : calls) {
            ChatCompletionMessageFunctionToolCall function = call.asFunction();
            Map<String, Object> args = ModelTools.arguments(function);
            report.line("  call %s args=%s id=%s", function.functionOrThrow().name().orElse("?"), args.keySet(),
                    function.id().isPresent());
            params.addMessage(ChatCompletionToolMessageParam.builder()
                    .toolCallId(function.id().orElseThrow())
                    .content("{\"team\":\"payments\",\"primary\":\"Alice Zhou\",\"secondary\":\"Bob Ray\"}")
                    .build());
        }

        ChatCompletion second = model.client.chat().completions().create(params.build());
        String answer = ModelTools.message(second).content().orElse("");
        report.line("round 2: finish=%s, answer mentions the tool's result: %s", ModelTools.finish(second),
                answer.contains("Alice"));
        report.print();

        assertThat(answer).as("the final answer uses the tool result").contains("Alice");
    }
}
