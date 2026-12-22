// LLM access behind our own LlmClient (ADR-0019). The OpenAI SDK speaks Chat Completions to any
// OpenAI-compatible endpoint (Meta Model API, OpenAI, vLLM, Ollama); its types never leave this module.
plugins {
    id("orgask.java-conventions")
}

dependencies {
    implementation(libs.openai.java)
    implementation(libs.jackson2.databind)
    implementation(libs.slf4j.api)

    // Spike (spike/mcp-tools): opt-in live tests against GitHub's MCP server. Test scope only.
    testImplementation(libs.mcp.sdk)
    testRuntimeOnly(libs.logback.classic)
}
