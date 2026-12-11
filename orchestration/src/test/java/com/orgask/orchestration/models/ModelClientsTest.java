package com.orgask.orchestration.models;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmResult;
import com.orgask.llm.SecretResolver;
import com.orgask.llm.EnvSecretResolver;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelClientsTest {

    private final Map<String, String> environment = new HashMap<>(Map.of("MODEL_API_KEY", "sk-one"));
    private final SecretResolver secrets = new EnvSecretResolver(environment::get);
    private final List<LlmEndpoint> built = new ArrayList<>();
    private final List<FakeClient> clients = new ArrayList<>();
    private final ModelClients modelClients = new ModelClients(secrets, endpoint -> {
        built.add(endpoint);
        FakeClient client = new FakeClient();
        clients.add(client);
        return client;
    });

    private final ProviderConfig meta = provider(ProviderConfig.OPENAI_COMPATIBLE, Optional.of("https://api.meta.ai/v1"),
            "env:MODEL_API_KEY");

    @Test
    void buildsAClientForTheProvidersUrlAndResolvedKey() {
        LlmClient client = modelClients.client(meta);

        assertThat(client).isSameAs(clients.getFirst());
        assertThat(built).singleElement().satisfies(endpoint -> {
            assertThat(endpoint.baseUrl()).isEqualTo("https://api.meta.ai/v1");
            assertThat(endpoint.apiKey().reveal()).isEqualTo("sk-one");
        });
    }

    @Test
    void reusesTheClientUntilTheKeyChanges() {
        LlmClient first = modelClients.client(meta);
        assertThat(modelClients.client(meta)).isSameAs(first);

        environment.put("MODEL_API_KEY", "sk-two");
        LlmClient rotated = modelClients.client(meta);

        assertThat(rotated).isNotSameAs(first);
        assertThat(built.getLast().apiKey().reveal()).isEqualTo("sk-two");
        assertThat(clients.getFirst().closed).as("the replaced client is closed").isTrue();
    }

    @Test
    void unsupportedApiStylesAreAConfigurationError() {
        LlmException failure = catchThrowableOfType(LlmException.class,
                () -> modelClients.client(provider("anthropic", Optional.of("https://api.meta.ai"), "env:MODEL_API_KEY")));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
        assertThat(failure.getMessage()).contains("anthropic");
        assertThat(built).isEmpty();
    }

    @Test
    void aProviderWithoutBaseUrlIsAConfigurationError() {
        LlmException failure = catchThrowableOfType(LlmException.class,
                () -> modelClients.client(provider(ProviderConfig.OPENAI_COMPATIBLE, Optional.empty(), "env:MODEL_API_KEY")));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
    }

    @Test
    void anUnresolvableSecretIsAConfigurationErrorThatNamesOnlyTheReference() {
        LlmException failure = catchThrowableOfType(LlmException.class,
                () -> modelClients.client(provider(ProviderConfig.OPENAI_COMPATIBLE, Optional.of("https://api.meta.ai/v1"),
                        "env:MISSING_KEY")));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
        assertThat(failure.getMessage()).contains("env:MISSING_KEY").doesNotContain("sk-one");
    }

    private static ProviderConfig provider(String apiStyle, Optional<String> baseUrl, String secretRef) {
        return new ProviderConfig(UUID.fromString("01900000-0000-7000-8000-0000000000e1"), "meta", apiStyle, baseUrl,
                secretRef, Optional.of("muse-spark-1.3"), Optional.of("muse-ember-1.1"));
    }

    private static final class FakeClient implements LlmClient, AutoCloseable {
        boolean closed;

        @Override
        public LlmResult complete(com.orgask.llm.LlmRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
