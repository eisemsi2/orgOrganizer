package com.orgask.llm;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIRetryableException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.ResponseFormatJsonSchema;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionAssistantMessageParam;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.openai.models.completions.CompletionUsage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link LlmClient} for OpenAI-compatible Chat Completions endpoints (Meta Model API, OpenAI, vLLM, Ollama), via the
 * official OpenAI Java SDK.
 *
 * <p>Sends only what reasoning models accept: model, developer + user message, {@code reasoning_effort},
 * {@code max_completion_tokens} and a strict {@code json_schema} response format. Error messages carry the HTTP
 * status and failure class only: provider error bodies can echo keys or prompts, so they are never included.
 */
public final class OpenAiCompatibleLlmClient implements LlmClient, AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

    private final OpenAIClient client;

    /**
     * @param timeout    for the whole call, including reasoning
     * @param maxRetries quick in-call retries of transient failures; longer retries are the caller's (Temporal's)
     */
    public OpenAiCompatibleLlmClient(LlmEndpoint endpoint, Duration timeout, int maxRetries) {
        this.client = OpenAIOkHttpClient.builder()
                .baseUrl(endpoint.baseUrl())
                .apiKey(endpoint.apiKey().reveal())
                .timeout(timeout)
                .maxRetries(maxRetries)
                .build();
    }

    @Override
    public LlmResult complete(LlmRequest request) {
        return result(request, create(params(request)));
    }

    @Override
    public ToolTurn converse(ToolConversation conversation) {
        ChatCompletion completion = create(params(conversation));
        ChatCompletionMessage message = message(completion);
        List<LlmToolCall> calls = new ArrayList<>();
        for (ChatCompletionMessageToolCall call : message.toolCalls().orElse(List.of())) {
            ChatCompletionMessageFunctionToolCall function = call.function()
                    .orElseThrow(() -> invalid("a tool call is not a function call"));
            String id = function.id().filter(v -> !v.isBlank()).orElseThrow(() -> invalid("a tool call has no id"));
            ChatCompletionMessageFunctionToolCall.Function f = function.function()
                    .orElseThrow(() -> invalid("a tool call has no function"));
            String name = f.name().filter(v -> !v.isBlank()).orElseThrow(() -> invalid("a tool call has no name"));
            String raw = f.arguments().orElse("");
            calls.add(new LlmToolCall(id, name, raw, argumentsObject(raw)));
        }
        return new ToolTurn(calls, completion.model().orElse(conversation.model()), usage(completion.usage()));
    }

    /** One call to the provider, its failures classified by whether retrying can help (ADR-0019). */
    private ChatCompletion create(ChatCompletionCreateParams params) {
        try {
            return client.chat().completions().create(params);
        } catch (OpenAIServiceException e) {
            throw serviceFailure(e);
        } catch (OpenAIIoException | OpenAIRetryableException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT,
                    "model call failed: network or timeout (%s)".formatted(e.getClass().getSimpleName()));
        } catch (OpenAIInvalidDataException e) {
            throw new LlmException(LlmException.Kind.INVALID_OUTPUT, "model call returned an unreadable response");
        } catch (OpenAIException e) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                    "model call failed (%s)".formatted(e.getClass().getSimpleName()));
        }
    }

    /** A tool round: the tools as functions, earlier rounds as assistant calls and tool results; no response format. */
    private static ChatCompletionCreateParams params(ToolConversation conversation) {
        ChatCompletionCreateParams.Builder params = ChatCompletionCreateParams.builder()
                .model(conversation.model())
                .reasoningEffort(com.openai.models.ReasoningEffort.of(conversation.effort().wireValue()))
                .maxCompletionTokens(conversation.maxOutputTokens())
                .addDeveloperMessage(conversation.instructions())
                .addUserMessage(conversation.input());
        for (LlmTool tool : conversation.tools()) {
            FunctionParameters.Builder schema = FunctionParameters.builder();
            tool.parameters().forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
            params.addFunctionTool(FunctionDefinition.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .parameters(schema.build())
                    .build());
        }
        for (ToolExchange exchange : conversation.exchanges()) {
            ChatCompletionAssistantMessageParam.Builder assistant = ChatCompletionAssistantMessageParam.builder();
            for (LlmToolCall call : exchange.calls()) {
                assistant.addToolCall(ChatCompletionMessageFunctionToolCall.builder()
                        .id(call.id())
                        .function(ChatCompletionMessageFunctionToolCall.Function.builder()
                                .name(call.name())
                                .arguments(call.rawArguments())
                                .build())
                        .build());
            }
            params.addMessage(assistant.build());
            for (ToolResult result : exchange.results()) {
                params.addMessage(ChatCompletionToolMessageParam.builder()
                        .toolCallId(result.callId())
                        .content(result.content())
                        .build());
            }
        }
        return params.build();
    }

    /** The model's arguments as a JSON object, or empty: a malformed call is reported to the model, not thrown. */
    private static Optional<Map<String, Object>> argumentsObject(String raw) {
        try {
            JsonNode node = JSON.readTree(raw);
            return node != null && node.isObject() ? Optional.of(JSON.convertValue(node, OBJECT)) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private static ChatCompletionCreateParams params(LlmRequest request) {
        ResponseFormatJsonSchema.JsonSchema.Schema.Builder schema = ResponseFormatJsonSchema.JsonSchema.Schema.builder();
        request.output().schema().forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
        return ChatCompletionCreateParams.builder()
                .model(request.model())
                .reasoningEffort(com.openai.models.ReasoningEffort.of(request.effort().wireValue()))
                .maxCompletionTokens(request.maxOutputTokens())
                .addDeveloperMessage(request.instructions())
                .addUserMessage(request.input())
                .responseFormat(ResponseFormatJsonSchema.builder()
                        .jsonSchema(ResponseFormatJsonSchema.JsonSchema.builder()
                                .name(request.output().name())
                                .strict(true)
                                .schema(schema.build())
                                .build())
                        .build())
                .build();
    }

    private static LlmException serviceFailure(OpenAIServiceException e) {
        int status = e.statusCode();
        boolean transientStatus = status == 408 || status == 409 || status == 429 || status >= 500;
        return new LlmException(transientStatus ? LlmException.Kind.TRANSIENT : LlmException.Kind.PERMANENT,
                "model call failed: HTTP %d%s".formatted(status, e.requestId().map(id -> " (request " + id + ")").orElse("")), status);
    }

    private static LlmResult result(LlmRequest request, ChatCompletion completion) {
        ChatCompletionMessage message = message(completion);
        if (message.refusal().filter(refusal -> !refusal.isBlank()).isPresent()) {
            throw invalid("the model refused to answer");
        }
        String content = message.content().filter(text -> !text.isBlank())
                .orElseThrow(() -> invalid("the response message is empty"));
        return new LlmResult(parseObject(content), completion.model().orElse(request.model()), usage(completion.usage()));
    }

    private static ChatCompletionMessage message(ChatCompletion completion) {
        return completion.choices().flatMap(choices -> choices.stream().findFirst())
                .flatMap(choice -> choice.message())
                .orElseThrow(() -> invalid("the response has no message"));
    }

    private static Map<String, Object> parseObject(String content) {
        JsonNode node;
        try {
            node = JSON.readTree(content);
        } catch (JacksonException e) {
            throw invalid("the response is not JSON");
        }
        if (node == null || !node.isObject()) {
            throw invalid("the response is not a JSON object");
        }
        return JSON.convertValue(node, OBJECT);
    }

    private static TokenUsage usage(Optional<CompletionUsage> usage) {
        if (usage.isEmpty()) {
            return TokenUsage.NONE;
        }
        CompletionUsage u = usage.get();
        long reasoning = u.completionTokensDetails().flatMap(details -> details.reasoningTokens()).orElse(0L);
        return new TokenUsage(u.promptTokens().orElse(0L), u.completionTokens().orElse(0L), reasoning);
    }

    private static LlmException invalid(String message) {
        return new LlmException(LlmException.Kind.INVALID_OUTPUT, "model output rejected: " + message);
    }

    @Override
    public void close() {
        client.close();
    }
}
