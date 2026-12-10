package com.orgask.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** ADR-0019 acceptance criterion 2. */
class EnvSecretResolverTest {

    private final EnvSecretResolver resolver = new EnvSecretResolver(Map.of("MODEL_API_KEY", "sk-secret-value")::get);

    @Test
    void resolvesAnEnvironmentVariableReference() {
        assertThat(resolver.resolve("env:MODEL_API_KEY").reveal()).isEqualTo("sk-secret-value");
    }

    @Test
    void aMissingVariableFailsNamingTheReference() {
        LlmException failure = catchThrowableOfType(LlmException.class, () -> resolver.resolve("env:OTHER_KEY"));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
        assertThat(failure.getMessage()).contains("env:OTHER_KEY");
    }

    @Test
    void unsupportedOrMalformedReferencesFail() {
        for (String ref : new String[] {"vault:secret/llm", "MODEL_API_KEY", "env:", " ", "env:BAD NAME"}) {
            LlmException failure = catchThrowableOfType(LlmException.class, () -> resolver.resolve(ref));
            assertThat(failure).as(ref).isNotNull();
            assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
            assertThat(failure.getMessage()).doesNotContain("sk-secret-value");
        }
    }

    @Test
    void anEmptyVariableIsTreatedAsMissing() {
        EnvSecretResolver blank = new EnvSecretResolver(Map.of("MODEL_API_KEY", "  ")::get);

        LlmException failure = catchThrowableOfType(LlmException.class, () -> blank.resolve("env:MODEL_API_KEY"));

        assertThat(failure.kind()).isEqualTo(LlmException.Kind.CONFIGURATION);
    }
}
