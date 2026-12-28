package com.orgask.orchestration.agents;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Which of a server's tools a node's agent is offered, and which calls may run (ADR-0025 §2), plus the agent loop's
 * limits (§3). Code decides, never the model: whatever the model asks for is checked here before anything reaches
 * the server.
 *
 * <ul>
 *   <li>A tool is offered if the grant allows it, the server has it, and its input schema has every scoped argument.
 *       So a tool that can't be confined to the scopes (such as {@code search_code}, which takes a free query) is
 *       never offered, whatever the grant lists. Nothing here is specific to one server.
 *   <li>A call may run if its tool is offered and its scoped arguments equal one scope exactly: same strings, no
 *       coercion, no mixing values from two scopes.
 * </ul>
 */
public final class ToolPolicy {

    public static final int MAX_ROUNDS = 5;
    public static final int MAX_CALLS = 8;
    public static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);
    public static final int MAX_OUTPUT_CHARS = 16_000;

    private final ToolGrant grant;

    public ToolPolicy(ToolGrant grant) {
        this.grant = Objects.requireNonNull(grant, "grant");
    }

    public ToolGrant grant() {
        return grant;
    }

    /** The server's tools the model may see, in the server's order. */
    public List<ToolSpec> offered(List<ToolSpec> serverTools) {
        return serverTools.stream()
                .filter(tool -> grant.allowedTools().contains(tool.name()))
                .filter(tool -> properties(tool).keySet().containsAll(grant.scopedArguments()))
                .toList();
    }

    /** Whether the model's call may run; a refusal says why, for the model and the record. */
    public Verdict check(List<ToolSpec> serverTools, String tool, Map<String, Object> arguments) {
        if (offered(serverTools).stream().noneMatch(t -> t.name().equals(tool))) {
            return Verdict.refuse("tool '" + tool + "' is not available to this node");
        }
        if (grant.scopes().isEmpty()) {
            return Verdict.allow();
        }
        for (Map<String, String> scope : grant.scopes()) {
            boolean matches = scope.entrySet().stream()
                    .allMatch(e -> e.getValue().equals(arguments.get(e.getKey())));
            if (matches) {
                return Verdict.allow(scope);
            }
        }
        return Verdict.refuse("arguments " + grant.scopedArguments() + " are not in this node's scopes");
    }

    /**
     * Cuts tool output to {@link #MAX_OUTPUT_CHARS} characters and remembers the full size. Characters are code points,
     * as Postgres's {@code char_length} counts them (V13's checks), so an emoji is one and is never cut in half.
     *
     * <p>A zero character, as in a UTF-16 file sent as text, becomes the replacement character: Postgres can't store
     * it, and the whole answer would fail after its model calls (#52). The size stays the same.
     */
    public static Output cap(String raw) {
        String text = raw.replace('\0', '\uFFFD');
        int chars = text.codePointCount(0, text.length());
        if (chars <= MAX_OUTPUT_CHARS) {
            return new Output(text, chars, false);
        }
        return new Output(text.substring(0, text.offsetByCodePoints(0, MAX_OUTPUT_CHARS)), chars, true);
    }

    @SuppressWarnings("unchecked")   // JSON Schema from the server: a map of property names, or anything else
    private static Map<String, Object> properties(ToolSpec tool) {
        return tool.inputSchema().get("properties") instanceof Map<?, ?> props ? (Map<String, Object>) props : Map.of();
    }

    /**
     * Whether a call may run; {@code reason} says why not.
     *
     * @param scope the grant's scope entry the arguments matched, which the review groups by (ADR-0025 §8a); empty
     *              for a grant without scopes and for a refusal
     */
    public record Verdict(boolean allowed, String reason, Map<String, String> scope) {

        public Verdict {
            Objects.requireNonNull(reason, "reason");
            scope = Map.copyOf(scope);
            if (!allowed && !scope.isEmpty()) {
                throw new IllegalArgumentException("a refused call runs under no scope");
            }
        }

        public static Verdict allow() {
            return allow(Map.of());
        }

        public static Verdict allow(Map<String, String> scope) {
            return new Verdict(true, "", scope);
        }

        public static Verdict refuse(String reason) {
            return new Verdict(false, reason, Map.of());
        }
    }

    /**
     * Tool output as the model and the record see it.
     *
     * @param fullChars the length before the cut
     */
    public record Output(String text, int fullChars, boolean truncated) {

        public Output {
            Objects.requireNonNull(text, "text");
        }
    }
}
