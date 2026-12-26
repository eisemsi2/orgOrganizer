package com.orgask.llm;

/**
 * Calls a model and returns its structured (JSON) answer.
 *
 * <p>Implementations do network I/O and may be slow; never call one while holding a database transaction. Failures
 * are {@link LlmException}s that say whether retrying can help.
 */
public interface LlmClient {

    LlmResult complete(LlmRequest request);

    /**
     * One tool round (ADR-0025 §3). Clients without tool support fail permanently, so an agent with tools on such a
     * provider is an explicit failure rather than a silent charter-only answer.
     */
    default ToolTurn converse(ToolConversation conversation) {
        throw new LlmException(LlmException.Kind.PERMANENT, "this model client does not support tool calls");
    }
}
