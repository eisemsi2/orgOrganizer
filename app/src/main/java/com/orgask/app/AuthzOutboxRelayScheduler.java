package com.orgask.app;

import com.orgask.authz.sync.AuthzOutboxRelay;
import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drains each tenant's authorization outbox on a fixed delay. Interim: this moves to a Temporal
 * workflow (durable retries, backoff, per-tenant parallelism) when orchestration lands.
 */
@Component
@ConditionalOnBooleanProperty(name = "orgask.authz.relay.enabled", matchIfMissing = true)
class AuthzOutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(AuthzOutboxRelayScheduler.class);

    private final TenantTransactions transactions;
    private final AuthzOutboxRelay relay;
    private final RelayProperties properties;

    AuthzOutboxRelayScheduler(TenantTransactions transactions, AuthzOutboxRelay relay, RelayProperties properties) {
        this.transactions = transactions;
        this.relay = relay;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${orgask.authz.relay.interval:2s}")
    void drainOutboxes() {
        for (TenantId tenant : transactions.tenantIds()) {
            try {
                AuthzOutboxRelay.Result result;
                do {
                    result = relay.processPending(tenant, properties.batchSize());
                } while (result.outboxRows() == properties.batchSize());
            } catch (RuntimeException e) {
                log.warn("Authorization outbox relay failed for tenant {}; rows stay pending", tenant, e);
            }
        }
    }
}
