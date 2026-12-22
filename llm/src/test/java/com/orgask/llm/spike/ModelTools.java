package com.orgask.llm.spike;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The model side of the spike: an OpenAI-compatible client (Meta's by default) from the same environment variables as
 * {@code LlmLiveIT}: {@code ORGASK_LIVE_LLM=true}, {@code MODEL_API_KEY}, optional {@code ORGASK_LIVE_LLM_BASE_URL} and
 * {@code ORGASK_LIVE_LLM_AGENT_MODEL}. Uses the SDK directly because {@code LlmClient} has no tool calls yet; that's
 * what the spike is finding out how to add.
 */
final class ModelTools {

    private static final ObjectMapper JSON = new ObjectMapper();

    final String apiKey;
    final String model;
    final OpenAIClient client;

    private ModelTools(String apiKey, String model, OpenAIClient client) {
        this.apiKey = apiKey;
        this.model = model;
        this.client = client;
    }

    static ModelTools connectOrSkip() {
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        OpenAIClient client = OpenAIOkHttpClient.builder()
                .baseUrl(GithubMcp.env("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1"))
                .apiKey(key)
                .timeout(Duration.ofSeconds(120))
                .maxRetries(1)
                .build();
        return new ModelTools(key, GithubMcp.env("ORGASK_LIVE_LLM_AGENT_MODEL", "muse-spark-1.3"), client);
    }

    /** A function tool from an MCP-style JSON Schema ({@code inputSchema}). Not strict: MCP schemas rarely qualify. */
    static FunctionDefinition function(String name, String description, Map<String, Object> inputSchema) {
        Map<String, JsonValue> schema = new LinkedHashMap<>();
        inputSchema.forEach((k, v) -> schema.put(k, JsonValue.from(v)));
        return FunctionDefinition.builder()
                .name(name)
                .description(description == null ? "" : description)
                .parameters(FunctionParameters.builder().putAllAdditionalProperties(schema).build())
                .build();
    }

    /** The call's arguments as a map; throws if the model's JSON is malformed (a finding worth reporting). */
    static Map<String, Object> arguments(ChatCompletionMessageFunctionToolCall call) {
        try {
            return JSON.readValue(call.functionOrThrow().argumentsOrThrow(), new TypeReference<>() {});
        } catch (java.io.IOException e) {
            throw new IllegalStateException("tool call arguments are not a JSON object", e);
        }
    }

    /** The first choice of a completion; the spike fails loudly if the reply has none. */
    static ChatCompletion.Choice first(ChatCompletion completion) {
        return completion.choices().flatMap(c -> c.stream().findFirst()).orElseThrow();
    }

    static ChatCompletionMessage message(ChatCompletion completion) {
        return first(completion).message().orElseThrow();
    }

    static String finish(ChatCompletion completion) {
        return first(completion).finishReason().map(Object::toString).orElse("-");
    }

    void close() {
        client.close();
    }
}
