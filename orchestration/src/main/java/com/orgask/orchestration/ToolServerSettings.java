package com.orgask.orchestration;

import java.util.Map;

/**
 * A tool server as a tenant admin registers it (ADR-0025 §6): Streamable HTTP, each holder's own token.
 *
 * @param headers extra request headers, e.g. {@code X-MCP-Readonly: true}; never secrets
 */
public record ToolServerSettings(String name, String endpoint, Map<String, String> headers) {}
