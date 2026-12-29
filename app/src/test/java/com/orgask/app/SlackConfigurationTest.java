package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.channel.slack.SlackException;
import com.orgask.channel.slack.SlackWorkspace;
import com.orgask.core.TenantId;
import com.orgask.llm.EnvSecretResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC2: Slack settings fail fast and say which setting is wrong, never a token. */
class SlackConfigurationTest {

    private static final UUID TENANT = UUID.randomUUID();

    @Test
    void tokensAreResolvedFromTheEnvironment() {
        EnvSecretResolver env = new EnvSecretResolver(Map.of("BOT", "xoxb-secret-1", "APP", "xapp-secret-2")::get);

        SlackConfiguration.SlackTokens tokens = SlackConfiguration.tokens(
                new SlackProperties(true, "T0ACME", TENANT, "env:BOT", "env:APP"), env);

        assertThat(tokens.bot().value()).isEqualTo("xoxb-secret-1");
        assertThat(tokens.app().value()).isEqualTo("xapp-secret-2");
        assertThat(tokens.toString()).doesNotContain("secret");
    }

    @Test
    void aMissingTokenNamesTheSettingAndVariableButNoValue() {
        EnvSecretResolver env = new EnvSecretResolver(Map.of("BOT", "xoxb-secret-1")::get);

        assertThatThrownBy(() -> SlackConfiguration.tokens(new SlackProperties(true, "T0ACME", TENANT, "env:BOT",
                "env:SLACK_APP_TOKEN"), env))
                .hasMessageContaining("orgask.slack.app-token-ref").hasMessageContaining("SLACK_APP_TOKEN")
                .hasMessageNotContaining("xoxb-secret-1");
    }

    @Test
    void theWorkspaceComesFromTheTokenUnlessItIsSet() {   // #43
        Supplier<SlackWorkspace> token = () -> new SlackWorkspace("T0ACME", "Acme");

        assertThat(SlackConfiguration.workspaceId(settings("", null), token)).isEqualTo("T0ACME");
        assertThat(SlackConfiguration.workspaceId(settings(null, null), token)).isEqualTo("T0ACME");
        assertThat(SlackConfiguration.workspaceId(settings("T0ACME", null), token)).isEqualTo("T0ACME");
        assertThatThrownBy(() -> SlackConfiguration.workspaceId(settings("T0OTHER", null), token))
                .hasMessage("orgask.slack.workspace-id is T0OTHER, but the bot token belongs to the workspace Acme (T0ACME). "
                        + "Leave ORGASK_SLACK_WORKSPACE_ID out, or use that workspace's own token");
    }

    @Test
    void aTokenThatSlackRefusesNamesTheSetting() {
        assertThatThrownBy(() -> SlackConfiguration.workspaceId(settings("", null), () -> {
            throw new SlackException(SlackException.Kind.PERMANENT, "slack auth.test: invalid_auth");
        })).hasMessage("orgask.slack.bot-token-ref: slack auth.test: invalid_auth");
    }

    @Test
    void theCompanyIsTheOnlyOneUnlessItIsSet() {
        TenantId only = TenantId.generate();

        assertThat(SlackConfiguration.company(settings("", null), () -> Optional.of(only)).get()).contains(only);
        assertThat(SlackConfiguration.company(settings("", TENANT), () -> {
            throw new IllegalStateException("not asked");
        }).get()).contains(new TenantId(TENANT));
    }

    @Test
    void withSeveralCompaniesItDoesNotStart() {
        List<String> connected = new ArrayList<>();
        SlackConfiguration.SlackLifecycle slack = new SlackConfiguration.SlackLifecycle(() -> connected.add("start"),
                () -> connected.add("stop"), () -> {
                    throw new IllegalStateException("more than one company");
                });

        assertThatThrownBy(slack::start).hasMessage("more than one company");
        assertThat(connected).isEmpty();
        assertThat(slack.isRunning()).isFalse();
    }

    @Test
    void withoutACompanyItStartsAnyway() {
        List<String> connected = new ArrayList<>();

        new SlackConfiguration.SlackLifecycle(() -> connected.add("start"), () -> connected.add("stop"), Optional::empty).start();

        assertThat(connected).containsExactly("start");
    }

    private static SlackProperties settings(String workspace, UUID tenant) {
        return new SlackProperties(true, workspace, tenant, "env:BOT", "env:APP");
    }
}
