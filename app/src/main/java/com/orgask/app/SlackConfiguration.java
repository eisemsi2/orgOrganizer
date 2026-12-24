package com.orgask.app;

import com.orgask.channel.slack.BoltSlackApi;
import com.orgask.channel.slack.SlackApi;
import com.orgask.channel.slack.SlackCaseResultNotifier;
import com.orgask.channel.slack.SlackChannel;
import com.orgask.channel.slack.SlackHumanTaskNotifier;
import com.orgask.channel.slack.SlackIdentities;
import com.orgask.channel.slack.SlackInteractions;
import com.orgask.channel.slack.SlackToken;
import com.orgask.channel.slack.WorkspaceTenants;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.llm.LlmException;
import com.orgask.llm.SecretResolver;
import com.orgask.orchestration.CaseService;
import com.orgask.orchestration.ClaimAction;
import com.orgask.orchestration.HumanTaskService;
import com.orgask.orchestration.ReviewView;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.orchestration.notify.LoggingHumanTaskNotifier;
import com.orgask.persistence.TenantTransactions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Slack as the chat channel (ADR-0020), only when {@code orgask.slack.enabled=true}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = "orgask.slack.enabled")
class SlackConfiguration {

    /** Both tokens, resolved once at startup. */
    record SlackTokens(SlackToken bot, SlackToken app) {}

    /** Fails startup with the setting and reference at fault, never a token value (ADR-0020 AC2). */
    static SlackTokens tokens(SlackProperties properties, SecretResolver secrets) {
        if (properties.workspaceId() == null || properties.workspaceId().isBlank()) {
            throw new IllegalStateException("orgask.slack.workspace-id is required when Slack is enabled");
        }
        if (properties.tenantId() == null) {
            throw new IllegalStateException("orgask.slack.tenant-id is required when Slack is enabled");
        }
        return new SlackTokens(token("orgask.slack.bot-token-ref", properties.botTokenRef(), secrets),
                token("orgask.slack.app-token-ref", properties.appTokenRef(), secrets));
    }

    private static SlackToken token(String setting, String reference, SecretResolver secrets) {
        try {
            return new SlackToken(secrets.resolve(reference).reveal());
        } catch (LlmException e) {
            throw new IllegalStateException(setting + ": " + e.getMessage(), e);
        }
    }

    @Bean
    SlackTokens slackTokens(SlackProperties properties, SecretResolver secrets) {
        return tokens(properties, secrets);
    }

    @Bean
    SlackApi slackApi(SlackTokens tokens) {
        return BoltSlackApi.connect(tokens.bot());
    }

    @Bean
    SlackIdentities slackIdentities(TenantTransactions transactions, SlackApi slack, SlackProperties properties) {
        return new SlackIdentities(transactions, slack, properties.workspaceId());
    }

    @Bean
    HumanTaskNotifier humanTaskNotifier(TenantTransactions transactions, SlackIdentities identities, SlackApi slack) {
        return new SlackHumanTaskNotifier(transactions, identities, slack, new LoggingHumanTaskNotifier());
    }

    @Bean
    CaseResultNotifier caseResultNotifier(TenantTransactions transactions, SlackApi slack, SlackProperties properties) {
        return new SlackCaseResultNotifier(transactions, slack, properties.workspaceId());
    }

    @Bean
    SlackInteractions slackInteractions(SlackProperties properties, SlackIdentities identities, SlackApi slack,
            TenantTransactions transactions, CaseService cases, HumanTaskService humans) {
        return new SlackInteractions(
                WorkspaceTenants.single(properties.workspaceId(), new TenantId(properties.tenantId())),
                identities, slack, transactions, new OrgGraphQueries(),
                new SlackInteractions.Asking() {
                    @Override
                    public UUID ask(TenantId tenant, UserId asker, UUID node, String question,
                            Optional<Duration> within, Map<String, String> channelRef) {
                        return cases.ask(tenant, asker, node, question, within
                                .map(timeout -> cases.defaultLimits(tenant, timeout))
                                .orElseGet(() -> cases.defaultLimits(tenant)), channelRef);
                    }

                    @Override
                    public Duration defaultTimeout(TenantId tenant) {
                        return Duration.ofMillis(cases.defaultLimits(tenant).timeoutMillis());
                    }
                },
                new SlackInteractions.Answering() {
                    @Override
                    public boolean isOpen(TenantId tenant, UserId user, UUID requestId) {
                        // A question or a hybrid node's draft (ADR-0023) still waiting for this user; reviews have
                        // their own flow (ADR-0022).
                        return humans.inbox(tenant, user).stream()
                                .anyMatch(r -> r.requestId().equals(requestId)
                                        && (r.kind().equals("answer") || r.kind().equals("approve_draft")));
                    }

                    @Override
                    public void answer(TenantId tenant, UserId user, UUID requestId, String text,
                            boolean declined) {
                        humans.answer(tenant, user, requestId, text, declined);
                    }
                },
                new SlackInteractions.Reviewing() {
                    @Override
                    public ReviewView review(TenantId tenant, UserId user, UUID requestId) {
                        return humans.review(tenant, user, requestId);
                    }

                    @Override
                    public void approve(TenantId tenant, UserId user, UUID requestId) {
                        humans.approve(tenant, user, requestId);
                    }

                    @Override
                    public void rewrite(TenantId tenant, UserId user, UUID requestId, String text) {
                        humans.rewrite(tenant, user, requestId, text);
                    }

                    @Override
                    public void decideAllClaims(TenantId tenant, UserId user, UUID requestId, String action) {
                        humans.decideAllClaims(tenant, user, requestId, action);
                    }

                    @Override
                    public void decideClaims(TenantId tenant, UserId user, UUID requestId, Map<String, String> groups,
                            List<ClaimAction> claims) {
                        humans.decideClaims(tenant, user, requestId, groups, claims);
                    }
                });
    }

    @Bean
    SlackLifecycle slackChannel(SlackTokens tokens, SlackInteractions interactions) {
        return new SlackLifecycle(new SlackChannel(tokens.app(), tokens.bot(), interactions));
    }

    /** Connects once the context is ready (after the Temporal workers), disconnects first on shutdown. */
    static final class SlackLifecycle implements SmartLifecycle {

        private final SlackChannel channel;
        private volatile boolean running;

        SlackLifecycle(SlackChannel channel) {
            this.channel = channel;
        }

        @Override
        public void start() {
            channel.start();
            running = true;
        }

        @Override
        public void stop() {
            channel.close();
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public int getPhase() {
            return SmartLifecycle.DEFAULT_PHASE + 100;
        }
    }
}
