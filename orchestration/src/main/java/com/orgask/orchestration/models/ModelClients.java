package com.orgask.orchestration.models;

import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.llm.SecretResolver;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns a provider's configuration into an {@link LlmClient}: resolves its secret reference and reuses one client per
 * provider until its URL or key changes (key rotation needs no restart).
 */
public final class ModelClients {

    private static final Logger log = LoggerFactory.getLogger(ModelClients.class);

    /** The cached client, and what it was built from. The key is kept only as a hash. */
    private record Cached(String baseUrl, String keyHash, LlmClient client) {}

    private final SecretResolver secrets;
    private final Function<LlmEndpoint, LlmClient> factory;
    private final Map<UUID, Cached> clients = new ConcurrentHashMap<>();

    /** @param factory builds a client for an endpoint, e.g. {@code OpenAiCompatibleLlmClient} */
    public ModelClients(SecretResolver secrets, Function<LlmEndpoint, LlmClient> factory) {
        this.secrets = secrets;
        this.factory = factory;
    }

    /**
     * @throws LlmException of kind {@code CONFIGURATION} if the provider cannot be used: unsupported API style, no base
     *                      URL, or an unresolvable secret reference
     */
    public LlmClient client(ProviderConfig provider) {
        if (!ProviderConfig.OPENAI_COMPATIBLE.equals(provider.apiStyle())) {
            throw configuration("provider '%s' uses api_style '%s'; only %s is supported".formatted(
                    provider.name(), provider.apiStyle(), ProviderConfig.OPENAI_COMPATIBLE));
        }
        String baseUrl = provider.baseUrl()
                .orElseThrow(() -> configuration("provider '%s' has no base_url".formatted(provider.name())));
        ApiKey key = secrets.resolve(provider.secretRef());
        String keyHash = sha256(key.reveal());

        Cached cached = clients.compute(provider.id(), (id, current) -> {
            if (current != null && current.baseUrl().equals(baseUrl) && current.keyHash().equals(keyHash)) {
                return current;
            }
            if (current != null) {
                log.info("LLM provider {} changed URL or key; replacing its client", id);
                close(current.client());
            }
            return new Cached(baseUrl, keyHash, factory.apply(new LlmEndpoint(baseUrl, key)));
        });
        return cached.client();
    }

    private static void close(LlmClient client) {
        if (client instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("Closing a replaced LLM client failed", e);
            }
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    private static LlmException configuration(String message) {
        return new LlmException(LlmException.Kind.CONFIGURATION, message);
    }
}
