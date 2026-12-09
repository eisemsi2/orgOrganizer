package io.github.eisemsi2.orgorganizer.app;

import io.github.eisemsi2.orgorganizer.authz.AuthzSchema;
import io.github.eisemsi2.orgorganizer.authz.SchemaManager;
import io.github.eisemsi2.orgorganizer.authz.spicedb.SpiceDbClient;
import io.github.eisemsi2.orgorganizer.authz.sync.AuthzOutboxRelay;
import io.github.eisemsi2.orgorganizer.persistence.TenantTransactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class AuthzConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuthzConfiguration.class);

    @Bean(destroyMethod = "close")
    SpiceDbClient spiceDbClient(SpiceDbProperties properties) {
        return SpiceDbClient.connect(properties.endpoint(), properties.presharedKey(), properties.plaintext(),
                properties.timeout());
    }

    @Bean
    TenantTransactions tenantTransactions(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        return new TenantTransactions(jdbc, transactionManager);
    }

    @Bean
    AuthzOutboxRelay authzOutboxRelay(TenantTransactions transactions, SpiceDbClient spiceDb) {
        return new AuthzOutboxRelay(transactions, spiceDb);
    }

    @Bean
    ApplicationRunner authzSchemaInitializer(SpiceDbProperties properties, SchemaManager schemaManager) {
        return args -> {
            if (properties.writeSchemaOnStartup() && schemaManager.ensureSchema(AuthzSchema.text())) {
                log.info("Wrote authorization schema to SpiceDB");
            }
        };
    }
}
