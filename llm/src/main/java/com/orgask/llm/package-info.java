/**
 * LLM access for OrgAsk (ADR-0019): {@link com.orgask.llm.LlmClient} is the only type other modules use to call a
 * model. Calls return JSON that matches a schema the caller supplies (structured output). The OpenAI SDK, used to
 * speak Chat Completions to any OpenAI-compatible endpoint, stays inside this module (ArchUnit rule).
 */
package com.orgask.llm;
