package com.orgask.llm;

/** Turns a stored secret reference ({@code llm_providers.secret_ref}) into the secret (NFR-17). */
public interface SecretResolver {

    /**
     * @throws LlmException of kind {@link LlmException.Kind#CONFIGURATION} if the reference cannot be resolved; the
     *                      message names the reference, never a value
     */
    ApiKey resolve(String secretRef);
}
