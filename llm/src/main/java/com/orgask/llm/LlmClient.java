package com.orgask.llm;

/**
 * Calls a model and returns its structured (JSON) answer.
 *
 * <p>Implementations do network I/O and may be slow; never call one while holding a database transaction. Failures
 * are {@link LlmException}s that say whether retrying can help.
 */
public interface LlmClient {

    LlmResult complete(LlmRequest request);
}
