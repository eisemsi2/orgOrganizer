package com.orgask.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Connection to the Temporal server.
 *
 * @param target        host:port of the Temporal frontend
 * @param namespace     Temporal namespace
 * @param workerEnabled run workflow and activity workers in this process
 */
@ConfigurationProperties("orgask.temporal")
public record TemporalProperties(
        @DefaultValue("localhost:7233") String target,
        @DefaultValue("default") String namespace,
        @DefaultValue("true") boolean workerEnabled) {}
