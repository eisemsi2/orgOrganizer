package io.github.eisemsi2.orgorganizer.app;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Connection to SpiceDB.
 *
 * @param endpoint             host:port of the gRPC API
 * @param presharedKey         SpiceDB preshared key (from a secret store in production)
 * @param plaintext            unencrypted connection; local development only
 * @param timeout              deadline per call
 * @param writeSchemaOnStartup write authz/schema.zed at startup if SpiceDB holds a different schema
 */
@ConfigurationProperties("orgorganizer.spicedb")
public record SpiceDbProperties(
        String endpoint,
        String presharedKey,
        @DefaultValue("false") boolean plaintext,
        @DefaultValue("5s") Duration timeout,
        @DefaultValue("true") boolean writeSchemaOnStartup) {}
