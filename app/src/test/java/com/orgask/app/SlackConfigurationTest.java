package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.llm.EnvSecretResolver;
import java.util.Map;
import java.util.UUID;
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
    void theWorkspaceAndTenantAreRequired() {
        EnvSecretResolver env = new EnvSecretResolver(Map.of("BOT", "b", "APP", "a")::get);

        assertThatThrownBy(() -> SlackConfiguration.tokens(new SlackProperties(true, " ", TENANT, "env:BOT", "env:APP"), env))
                .hasMessageContaining("orgask.slack.workspace-id");
        assertThatThrownBy(() -> SlackConfiguration.tokens(new SlackProperties(true, "T0ACME", null, "env:BOT", "env:APP"), env))
                .hasMessageContaining("orgask.slack.tenant-id");
    }
}
