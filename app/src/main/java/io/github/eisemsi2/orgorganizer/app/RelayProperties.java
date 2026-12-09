package io.github.eisemsi2.orgorganizer.app;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Outbox relay schedule (until it moves to a Temporal workflow). */
@ConfigurationProperties("orgorganizer.authz.relay")
public record RelayProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2s") Duration interval,
        @DefaultValue("500") int batchSize) {}
