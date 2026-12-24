package com.orgask.orchestration;

import java.util.List;
import java.util.Map;

/**
 * What a node's holder switches on for its agent on one server (ADR-0025 §2).
 *
 * @param allowedTools  the tools the agent may call; at least one
 * @param allowedScopes the argument values every call must match one of, e.g. {@code {owner: acme, repo: payments-api}}
 * @param label         the sensitivity of what comes back: {@code internal}, {@code confidential} or {@code restricted}
 */
public record ToolGrantSettings(List<String> allowedTools, List<Map<String, String>> allowedScopes, String label) {}
