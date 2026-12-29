package com.orgask.app;

import com.orgask.channel.slack.BoltSlackApi;
import com.orgask.channel.slack.OnlyCompany;
import com.orgask.channel.slack.SlackApi;
import com.orgask.channel.slack.SlackCaseResultNotifier;
import com.orgask.channel.slack.SlackChannel;
import com.orgask.channel.slack.SlackException;
import com.orgask.channel.slack.SlackHumanTaskNotifier;
import com.orgask.channel.slack.SlackIdentities;
import com.orgask.channel.slack.SlackInteractions;
import com.orgask.channel.slack.SlackToken;
import com.orgask.channel.slack.SlackWorkspace;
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
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    /** The Slack team id this installation serves. */
    record Workspace(String id) {}

    /** Fails startup with the setting and reference at fault, never a token value (ADR-0020 AC2). */
    static SlackTokens tokens(SlackProperties properties, SecretResolver secrets) {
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

    /** The workspace that the bot token belongs to. A different one in the settings is a mistake, never a choice. */
    static String workspaceId(SlackProperties properties, Supplier<SlackWorkspace> ofToken) {
        SlackWorkspace workspace;
        try {
            workspace = ofToken.get();
        } catch (SlackException e) {
            throw new IllegalStateException("orgask.slack.bot-token-ref: " + e.getMessage(), e);
        }
        String set = properties.workspaceId();
        if (set != null && !set.isBlank() && !set.equals(workspace.id())) {
            throw new IllegalStateException(("orgask.slack.workspace-id is %s, but the bot token belongs to the workspace %s (%s). "
                    + "Leave ORGASK_SLACK_WORKSPACE_ID out, or use that workspace's own token")
                    .formatted(set, workspace.name(), workspace.id()));
        }
        return workspace.id();
    }

    /** The company in the settings, else the only one in the database. */
    static Supplier<Optional<TenantId>> company(SlackProperties properties, Supplier<Optional<TenantId>> only) {
        return properties.tenantId() == null ? only : () -> Optional.of(new TenantId(properties.tenantId()));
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
    Workspace slackWorkspace(SlackProperties properties, SlackApi slack) {
        return new Workspace(workspaceId(properties, slack::workspace));
    }

    @Bean
    SlackIdentities slackIdentities(TenantTransactions transactions, SlackApi slack, Workspace workspace) {
        return new SlackIdentities(transactions, slack, workspace.id());
    }

    @Bean
    HumanTaskNotifier humanTaskNotifier(TenantTransactions transactions, SlackIdentities identities, SlackApi slack) {
        return new SlackHumanTaskNotifier(transactions, identities, slack, new LoggingHumanTaskNotifier());
    }

    @Bean
    CaseResultNotifier caseResultNotifier(TenantTransactions transactions, SlackApi slack, Workspace workspace) {
        return new SlackCaseResultNotifier(transactions, slack, workspace.id());
    }

    @Bean
    SlackInteractions slackInteractions(SlackProperties properties, Workspace workspace, SlackIdentities identities, SlackApi slack,
            TenantTransactions transactions, CaseService cases, HumanTaskService humans) {
        return new SlackInteractions(
                WorkspaceTenants.single(workspace.id(), company(properties, new OnlyCompany(transactions)::find)),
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
    SlackLifecycle slackChannel(SlackTokens tokens, SlackInteractions interactions, SlackProperties properties,
            TenantTransactions transactions) {
        SlackChannel channel = new SlackChannel(tokens.app(), tokens.bot(), interactions);
        return new SlackLifecycle(channel::start, channel::close, company(properties, new OnlyCompany(transactions)::find));
    }

    /** Connects once the context is ready (after the Temporal workers), disconnects first on shutdown. */
    static final class SlackLifecycle implements SmartLifecycle {

        private static final Logger log = LoggerFactory.getLogger(SlackLifecycle.class);

        private final Runnable connect;
        private final Runnable disconnect;
        private final Supplier<Optional<TenantId>> company;
        private volatile boolean running;

        SlackLifecycle(Runnable connect, Runnable disconnect, Supplier<Optional<TenantId>> company) {
            this.connect = connect;
            this.disconnect = disconnect;
            this.company = company;
        }

        @Override
        public void start() {
            if (company.get().isEmpty()) {
                log.warn("There is no company yet. Load your org with ./deploy/org.sh org.yaml: Slack works right after that, "
                        + "without a restart.");
            }
            connect.run();
            running = true;
        }

        @Override
        public void stop() {
            disconnect.run();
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
