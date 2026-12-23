package com.orgask.orchestration;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A registered tool server, for tenant admins (ADR-0025 §6).
 *
 * @param credentials which user each token reference belongs to; references name a secret, never hold one
 */
public record ToolServerView(UUID id, String name, String endpoint, Map<String, String> headers,
        List<Credential> credentials) {

    /** One user's token reference ({@code env:NAME}). */
    public record Credential(UUID userId, String secretRef) {}
}
