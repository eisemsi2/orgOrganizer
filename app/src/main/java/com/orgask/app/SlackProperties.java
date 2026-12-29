package com.orgask.app;

import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Slack channel (ADR-0020). One installation serves one workspace and one tenant. Tokens are references such as
 * {@code env:SLACK_BOT_TOKEN}, resolved at startup and never stored or logged.
 *
 * @param enabled     off by default: without it, people use the REST API and notices go to the log
 * @param workspaceId the Slack team id ({@code T…}); only needed to insist on one, because the bot token says it.
 *                    Payloads from any other workspace are ignored
 * @param tenantId    the OrgAsk tenant that workspace belongs to; only needed if the database has several
 * @param botTokenRef the bot token ({@code xoxb-…}): posting, DMs, modals, user lookups
 * @param appTokenRef the app-level token ({@code xapp-…}) with {@code connections:write}: the Socket Mode connection
 */
@ConfigurationProperties("orgask.slack")
public record SlackProperties(
        @DefaultValue("false") boolean enabled,
        String workspaceId,
        UUID tenantId,
        @DefaultValue("env:SLACK_BOT_TOKEN") String botTokenRef,
        @DefaultValue("env:SLACK_APP_TOKEN") String appTokenRef) {}
