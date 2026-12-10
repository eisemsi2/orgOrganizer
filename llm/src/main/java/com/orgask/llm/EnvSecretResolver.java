package com.orgask.llm;

import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** Resolves {@code env:NAME} references from environment variables. Other schemes (Vault, ...) come later. */
public final class EnvSecretResolver implements SecretResolver {

    private static final String SCHEME = "env:";
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final UnaryOperator<String> environment;

    /** @param environment looks up a variable by name, returning {@code null} if unset */
    public EnvSecretResolver(UnaryOperator<String> environment) {
        this.environment = environment;
    }

    public static EnvSecretResolver system() {
        return new EnvSecretResolver(System::getenv);
    }

    @Override
    public ApiKey resolve(String secretRef) {
        if (secretRef == null || !secretRef.startsWith(SCHEME)) {
            throw configuration("unsupported secret reference '%s': only env:NAME is supported".formatted(secretRef));
        }
        String name = secretRef.substring(SCHEME.length());
        if (!NAME.matcher(name).matches()) {
            throw configuration("malformed secret reference '%s'".formatted(secretRef));
        }
        String value = environment.apply(name);
        if (value == null || value.isBlank()) {
            throw configuration("secret reference '%s' names an environment variable that is not set".formatted(secretRef));
        }
        return new ApiKey(value.strip());
    }

    private static LlmException configuration(String message) {
        return new LlmException(LlmException.Kind.CONFIGURATION, message);
    }
}
