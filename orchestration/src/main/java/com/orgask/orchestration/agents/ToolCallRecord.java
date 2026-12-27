package com.orgask.orchestration.agents;

import com.orgask.core.SensitivityLabel;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One tool call of an agent answer, as stored in {@code tool_calls} (ADR-0025 §3): the evidence a review shows and
 * the audit record. Refused calls are recorded too.
 *
 * @param ordinal         the call's number in the answer (1, 2, ...), which claims cite
 * @param fetchedAsUserId whose credential made the call; null when refused (no server was reached)
 * @param output          the output as the model saw it, at most {@link ToolPolicy#MAX_OUTPUT_CHARS}
 * @param outputChars     the output's full length before the cut
 * @param scope           the grant scope entry the call ran under (ADR-0025 §8a); empty when refused or unscoped
 */
public record ToolCallRecord(UUID id, int ordinal, UUID serverId, String serverName, String tool,
        Map<String, Object> arguments, Outcome outcome, UUID fetchedAsUserId, String output, int outputChars,
        boolean truncated, SensitivityLabel label, Map<String, String> scope) {

    /** A call recorded without the scope it ran under. */
    public ToolCallRecord(UUID id, int ordinal, UUID serverId, String serverName, String tool,
            Map<String, Object> arguments, Outcome outcome, UUID fetchedAsUserId, String output, int outputChars,
            boolean truncated, SensitivityLabel label) {
        this(id, ordinal, serverId, serverName, tool, arguments, outcome, fetchedAsUserId, output, outputChars,
                truncated, label, Map.of());
    }

    public enum Outcome {
        OK, ERROR, REFUSED, TIMED_OUT;

        /** The value stored in {@code tool_calls.outcome}. */
        public String dbValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public ToolCallRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(tool, "tool");
        // Not Map.copyOf: JSON arguments may hold null ({"labels": null}), and the call must still be recorded.
        arguments = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(arguments));
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(label, "label");
        scope = Map.copyOf(scope);
        if (outcome == Outcome.REFUSED && !scope.isEmpty()) {
            throw new IllegalArgumentException("a refused call runs under no scope");
        }
        if ((outcome == Outcome.REFUSED) != (fetchedAsUserId == null)) {
            throw new IllegalArgumentException("a call is made as someone exactly when it isn't refused");
        }
    }

    /** Whether a claim may cite this call: it ran and returned something. */
    public boolean citable() {
        return outcome == Outcome.OK || outcome == Outcome.ERROR;
    }

    /**
     * Whether the agent read data through this call (Q18): it ran and its output isn't empty. After such a call every
     * statement of the answer is held for the holder, cited or not (ADR-0025 §4).
     */
    public boolean returnedData() {
        return citable() && !output.isBlank();
    }
}
