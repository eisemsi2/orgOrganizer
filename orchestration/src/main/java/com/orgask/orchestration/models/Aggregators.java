package com.orgask.orchestration.models;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.orchestration.aggregation.Aggregation;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.aggregation.ChildResult;
import com.orgask.orchestration.aggregation.LlmAggregator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Aggregates with the tenant's routing model (ADR-0021): rules unless one of the tenant's providers has a
 * {@code router_model}. An unusable provider falls back to rules, and the aggregation says why.
 */
public final class Aggregators {

    private final ModelClients clients;
    private final Aggregator rules;

    public Aggregators(ModelClients clients, Aggregator rules) {
        this.clients = Objects.requireNonNull(clients, "clients");
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    /** @param routerProvider the tenant's provider with a routing model, if any */
    public Aggregation aggregate(Optional<ProviderConfig> routerProvider, String question, List<ChildResult> children) {
        if (routerProvider.isEmpty() || routerProvider.get().routerModel().isEmpty()) {
            return Aggregation.byRules(rules.aggregate(children));
        }
        ProviderConfig provider = routerProvider.get();
        LlmClient client;
        try {
            client = clients.client(provider);
        } catch (LlmException e) {
            // Unusable provider: the aggregator reports the failure and falls back to rules.
            client = request -> {
                throw e;
            };
        }
        return new LlmAggregator(client, provider.routerModel().get(), rules).aggregate(question, children);
    }
}
