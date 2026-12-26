package com.orgask.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-0025 §3: tool rounds over Chat Completions, against a local stub server (no network). */
class OpenAiCompatibleToolCallsTest {

    private static final String KEY = "sk-test-0123456789";

    private static final LlmTool LIST_ISSUES = new LlmTool("list_issues", "List a repository's issues.", Map.of(
            "type", "object",
            "properties", Map.of("owner", Map.of("type", "string"), "repo", Map.of("type", "string")),
            "required", List.of("owner", "repo")));

    private static final ToolConversation FIRST_ROUND = new ToolConversation("muse-spark-1.3", ReasoningEffort.LOW,
            "Use the tools.", "<question>Is payments ready?</question>", List.of(LIST_ISSUES), List.of(), 4000);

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
    void sendsTheToolsAsFunctionsWithoutAResponseFormat() {
        server.reply(200, completion(null, "stop", "\"content\": \"done\""));

        client.converse(FIRST_ROUND);

        JsonNode body = server.requests().getFirst().body();
        assertThat(body.path("model").asText()).isEqualTo("muse-spark-1.3");
        assertThat(body.path("reasoning_effort").asText()).isEqualTo("low");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(4000);
        assertThat(body.has("response_format")).as("tool rounds don't constrain the output").isFalse();
        assertThat(body.path("messages").size()).isEqualTo(2);
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("developer");
        assertThat(body.path("messages").get(1).path("content").asText()).isEqualTo("<question>Is payments ready?</question>");

        JsonNode tool = body.path("tools").get(0);
        assertThat(tool.path("type").asText()).isEqualTo("function");
        assertThat(tool.path("function").path("name").asText()).isEqualTo("list_issues");
        assertThat(tool.path("function").path("description").asText()).isEqualTo("List a repository's issues.");
        assertThat(tool.path("function").path("parameters").path("required").size()).isEqualTo(2);
        assertThat(tool.path("function").has("strict")).as("MCP schemas rarely meet strict mode").isFalse();
    }

    @Test
    void returnsTheModelsToolCallsWithParsedArguments() {
        server.reply(200, completion("""
                [{"id": "call_1", "type": "function",
                  "function": {"name": "list_issues", "arguments": "{\\"owner\\": \\"acme\\", \\"repo\\": \\"web\\"}"}}]""",
                "tool_calls", "\"content\": null"));

        ToolTurn turn = client.converse(FIRST_ROUND);

        assertThat(turn.finished()).isFalse();
        assertThat(turn.calls()).singleElement().satisfies(call -> {
            assertThat(call.id()).isEqualTo("call_1");
            assertThat(call.name()).isEqualTo("list_issues");
            assertThat(call.arguments()).contains(Map.of("owner", "acme", "repo", "web"));
            assertThat(call.rawArguments()).contains("\"acme\"");
        });
        assertThat(turn.model()).isEqualTo("muse-spark-1.3");
    }

    @Test
    void argumentsThatAreNotAJsonObjectAreReportedNotThrown() {
        server.reply(200, completion("""
                [{"id": "c1", "type": "function", "function": {"name": "list_issues", "arguments": "{not json"}},
                 {"id": "c2", "type": "function", "function": {"name": "list_issues", "arguments": "[1, 2]"}}]""",
                "tool_calls", "\"content\": null"));

        ToolTurn turn = client.converse(FIRST_ROUND);

        assertThat(turn.calls()).extracting(LlmToolCall::arguments).containsExactly(Optional.empty(), Optional.empty());
    }

    @Test
    void noToolCallsMeansTheModelIsDone() {
        server.reply(200, completion(null, "stop", "\"content\": \"I have what I need.\""));

        ToolTurn turn = client.converse(FIRST_ROUND);

        assertThat(turn.finished()).isTrue();
        assertThat(turn.calls()).isEmpty();
    }

    @Test
    void sendsEarlierRoundsBackAsAssistantCallsAndToolResults() {
        server.reply(200, completion(null, "stop", "\"content\": \"done\""));
        LlmToolCall call = new LlmToolCall("call_1", "list_issues", "{\"owner\": \"acme\", \"repo\": \"web\"}",
                Optional.of(Map.of("owner", "acme", "repo", "web")));
        ToolConversation second = new ToolConversation("muse-spark-1.3", ReasoningEffort.LOW, "Use the tools.",
                "<question>Is payments ready?</question>", List.of(LIST_ISSUES),
                List.of(new ToolExchange(List.of(call), List.of(new ToolResult("call_1", "<tool_output>[]</tool_output>")))),
                4000);

        client.converse(second);

        JsonNode messages = server.requests().getFirst().body().path("messages");
        assertThat(messages.size()).isEqualTo(4);
        JsonNode assistant = messages.get(2);
        assertThat(assistant.path("role").asText()).isEqualTo("assistant");
        assertThat(assistant.path("tool_calls").get(0).path("id").asText()).isEqualTo("call_1");
        assertThat(assistant.path("tool_calls").get(0).path("function").path("name").asText()).isEqualTo("list_issues");
        assertThat(assistant.path("tool_calls").get(0).path("function").path("arguments").asText())
                .isEqualTo("{\"owner\": \"acme\", \"repo\": \"web\"}");
        JsonNode result = messages.get(3);
        assertThat(result.path("role").asText()).isEqualTo("tool");
        assertThat(result.path("tool_call_id").asText()).isEqualTo("call_1");
        assertThat(result.path("content").asText()).isEqualTo("<tool_output>[]</tool_output>");
    }

    @Test
    void failuresAreClassifiedAsForCompletions() {
        server.reply(429, "{\"error\": {\"message\": \"slow down\", \"type\": \"rate_limit\"}}");

        LlmException e = catchThrowableOfType(LlmException.class, () -> client.converse(FIRST_ROUND));

        assertThat(e.kind()).isEqualTo(LlmException.Kind.TRANSIENT);
    }

    @Test
    void aToolCallWithoutAnIdIsInvalidOutput() {
        server.reply(200, completion("""
                [{"type": "function", "function": {"name": "list_issues", "arguments": "{}"}}]""",
                "tool_calls", "\"content\": null"));

        LlmException e = catchThrowableOfType(LlmException.class, () -> client.converse(FIRST_ROUND));

        assertThat(e.kind()).isEqualTo(LlmException.Kind.INVALID_OUTPUT);
    }

    @Test
    void aClientWithoutToolSupportSaysSo() {
        LlmClient plain = request -> {
            throw new AssertionError("not called");
        };

        LlmException e = catchThrowableOfType(LlmException.class, () -> plain.converse(FIRST_ROUND));

        assertThat(e.kind()).isEqualTo(LlmException.Kind.PERMANENT);
    }

    private static String completion(String toolCalls, String finish, String content) {
        return """
                {"id": "c", "object": "chat.completion", "created": 1, "model": "muse-spark-1.3",
                 "choices": [{"index": 0, "finish_reason": "%s",
                   "message": {"role": "assistant", %s%s}}],
                 "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}}"""
                .formatted(finish, content, toolCalls == null ? "" : ", \"tool_calls\": " + toolCalls);
    }
}
