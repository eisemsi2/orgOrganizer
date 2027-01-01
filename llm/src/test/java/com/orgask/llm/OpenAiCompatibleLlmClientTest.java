package com.orgask.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ADR-0019 acceptance criteria 1-3, against a local stub server (no network). */
class OpenAiCompatibleLlmClientTest {

    private static final String KEY = "sk-test-0123456789";

    private static final OutputSchema SCHEMA = new OutputSchema("routing_decision", Map.of(
            "type", "object",
            "properties", Map.of("action", Map.of("type", "string", "enum", List.of("delegate", "decline"))),
            "required", List.of("action"),
            "additionalProperties", false));

    private static final LlmRequest REQUEST = new LlmRequest("muse-ember-1.1", ReasoningEffort.LOW,
            "Decide what to do.", "<question>Is the launch on track?</question>", SCHEMA, 2000);

    private StubChatServer server;
    private OpenAiCompatibleLlmClient client;

    @BeforeEach
    void start() {
        server = new StubChatServer();
        client = new OpenAiCompatibleLlmClient(new LlmEndpoint(server.baseUrl(), new ApiKey(KEY)), Duration.ofSeconds(2), 0);
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void sendsAChatCompletionWithModelEffortAndStrictSchema() {
        server.replyWithContent("{\"action\": \"delegate\"}");

        client.complete(REQUEST);

        assertThat(server.requests()).hasSize(1);
        StubChatServer.Recorded request = server.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.header("Authorization")).isEqualTo("Bearer " + KEY);

        JsonNode body = request.body();
        assertThat(body.path("model").asText()).isEqualTo("muse-ember-1.1");
        assertThat(body.path("reasoning_effort").asText()).isEqualTo("low");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(2000);
        assertThat(body.path("messages").size()).isEqualTo(2);
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("developer");
        assertThat(body.path("messages").get(0).path("content").asText()).isEqualTo("Decide what to do.");
        assertThat(body.path("messages").get(1).path("role").asText()).isEqualTo("user");
        assertThat(body.path("messages").get(1).path("content").asText())
                .isEqualTo("<question>Is the launch on track?</question>");

        JsonNode format = body.path("response_format");
        assertThat(format.path("type").asText()).isEqualTo("json_schema");
        assertThat(format.path("json_schema").path("name").asText()).isEqualTo("routing_decision");
        assertThat(format.path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(format.path("json_schema").path("schema").path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(format.path("json_schema").path("schema").path("properties").path("action").path("enum").size())
                .isEqualTo(2);
    }

    @Test
    void neverSendsParametersReasoningModelsReject() {
        server.replyWithContent("{\"action\": \"delegate\"}");

        client.complete(REQUEST);

        JsonNode body = server.requests().getFirst().body();
        for (String rejected : List.of("stop", "n", "logprobs", "frequency_penalty", "presence_penalty", "logit_bias",
                "tool_choice", "tools", "temperature", "top_p")) {
            assertThat(body.has(rejected)).as("request must not send %s", rejected).isFalse();
        }
    }

    @Test
    void returnsTheParsedJsonModelAndUsage() {
        server.replyWithContent("{\"action\": \"delegate\", \"targets\": [{\"n\": 1}], \"note\": null}");

        LlmResult result = client.complete(REQUEST);

        assertThat(result.json()).containsEntry("action", "delegate").containsKey("note");
        assertThat(result.json().get("targets")).isEqualTo(List.of(Map.of("n", 1)));
        assertThat(result.model()).isEqualTo("muse-ember-1.1");
        assertThat(result.usage()).isEqualTo(new TokenUsage(120, 45, 30));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503})
    void rateLimitsAndServerErrorsAreTransient(int status) {
        server.reply(status, "{\"error\": {\"message\": \"try later\", \"type\": \"server_error\"}}");

        LlmException failure = catchThrowableOfType(LlmException.class, () -> client.complete(REQUEST));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.TRANSIENT);
        assertThat(failure.retryable()).isTrue();
        assertThat(failure.getMessage()).contains(String.valueOf(status));
        assertThat(failure.status()).hasValue(status);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 422})
    void rejectedRequestsArePermanent(int status) {
        server.reply(status, "{\"error\": {\"message\": \"no\", \"type\": \"invalid_request_error\"}}");

        LlmException failure = catchThrowableOfType(LlmException.class, () -> client.complete(REQUEST));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.PERMANENT);
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.getMessage()).contains(String.valueOf(status));
        assertThat(failure.status()).hasValue(status);
    }

    @Test
    void aTimeoutIsTransient() {
        server.replyWithContent("{\"action\": \"delegate\"}");
        server.delay(Duration.ofSeconds(4));

        LlmException failure = catchThrowableOfType(LlmException.class, () -> client.complete(REQUEST));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.TRANSIENT);
    }

    @Test
    void anUnreachableEndpointIsTransient() {
        String base = server.baseUrl();
        server.close();
        try (OpenAiCompatibleLlmClient unreachable = new OpenAiCompatibleLlmClient(
                new LlmEndpoint(base, new ApiKey(KEY)), Duration.ofSeconds(2), 0)) {
            LlmException failure = catchThrowableOfType(LlmException.class, () -> unreachable.complete(REQUEST));
            assertThat(failure.kind()).isEqualTo(LlmException.Kind.TRANSIENT);
            assertThat(failure.status()).isEmpty();
        }
    }

    @Test
    void contentThatIsNotAJsonObjectIsInvalidOutput() {
        for (String content : List.of("Sure! Here is the answer.", "[1, 2]", "\"text\"", "")) {
            server.replyWithContent(content);
            assertThatThrownBy(() -> client.complete(REQUEST))
                    .isInstanceOfSatisfying(LlmException.class,
                            e -> assertThat(e.kind()).isEqualTo(LlmException.Kind.INVALID_OUTPUT));
        }
    }

    @Test
    void aRefusalOrMissingChoiceIsInvalidOutput() {
        server.reply(200, """
                {"id": "c", "object": "chat.completion", "created": 1, "model": "m",
                 "choices": [{"index": 0, "finish_reason": "stop",
                              "message": {"role": "assistant", "content": null, "refusal": "I can't help."}}]}""");
        assertThatThrownBy(() -> client.complete(REQUEST)).isInstanceOfSatisfying(LlmException.class,
                e -> assertThat(e.kind()).isEqualTo(LlmException.Kind.INVALID_OUTPUT));

        server.reply(200, "{\"id\": \"c\", \"object\": \"chat.completion\", \"created\": 1, \"model\": \"m\", \"choices\": []}");
        assertThatThrownBy(() -> client.complete(REQUEST)).isInstanceOfSatisfying(LlmException.class,
                e -> assertThat(e.kind()).isEqualTo(LlmException.Kind.INVALID_OUTPUT));
    }

    @Test
    void failuresNeverRevealTheKeyOrThePrompt() {
        server.reply(401, "{\"error\": {\"message\": \"Incorrect API key provided: " + KEY + "\", \"type\": \"auth\"}}");

        LlmException failure = catchThrowableOfType(LlmException.class, () -> client.complete(REQUEST));

        for (Throwable t = failure; t != null; t = t.getCause()) {
            assertThat(String.valueOf(t.getMessage())).doesNotContain(KEY).doesNotContain("launch on track");
        }
        assertThat(new ApiKey(KEY).toString()).doesNotContain(KEY);
        assertThat(new LlmEndpoint(server.baseUrl(), new ApiKey(KEY)).toString()).doesNotContain(KEY);
    }
}
