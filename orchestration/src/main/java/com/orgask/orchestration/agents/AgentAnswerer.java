package com.orgask.orchestration.agents;

/**
 * Answers questions at agent-bound nodes. Called from a Temporal activity: implementations may do I/O
 * (LLM and tool calls) and may be retried, so they should be safe to call twice.
 */
public interface AgentAnswerer {

    AgentAnswer answer(AgentRequest request);
}
