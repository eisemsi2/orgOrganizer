package com.orgask.orchestration.agents;

/** Declines every question. Used until LLM-backed agents (direct provider SDKs, BYO keys) are wired in. */
public final class UnavailableAgentAnswerer implements AgentAnswerer {

    @Override
    public AgentAnswer answer(AgentRequest request) {
        return AgentAnswer.declined("agent answering is not available yet");
    }
}
