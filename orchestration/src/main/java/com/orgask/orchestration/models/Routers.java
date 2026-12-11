package com.orgask.orchestration.models;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.orchestration.routing.LlmRouter;
import com.orgask.orchestration.routing.Router;
import java.util.Optional;

/**
 * Chooses the router for a tenant (ADR-0019): rule-based unless one of the tenant's providers has a
 * {@code router_model}. A provider that cannot be used falls back to rules, and the routing reason says why (FR-B12).
 */
public final class Routers {

    private final ModelClients clients;
    private final Router rules;

    public Routers(ModelClients clients, Router rules) {
        this.clients = clients;
        this.rules = rules;
    }

    /** @param routerProvider the tenant's provider with a routing model, if any */
    public Router forProvider(Optional<ProviderConfig> routerProvider) {
        if (routerProvider.isEmpty() || routerProvider.get().routerModel().isEmpty()) {
            return rules;
        }
        ProviderConfig provider = routerProvider.get();
        LlmClient client;
        try {
            client = clients.client(provider);
        } catch (LlmException e) {
            // Unusable provider: the LLM router reports the failure and falls back to rules at each decision.
            client = request -> {
                throw e;
            };
        }
        return new LlmRouter(client, provider.routerModel().get(), rules);
    }
}
