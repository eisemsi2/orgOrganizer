// Tools over MCP (ADR-0009, ADR-0025): implements orchestration's ToolGateway with the official MCP Java SDK.
// MCP SDK types never leave this module (ArchUnit).
plugins {
    id("orgask.java-conventions")
}

dependencies {
    api(project(":orchestration"))
    implementation(libs.mcp.sdk)
    implementation(libs.slf4j.api)

    testImplementation(libs.jackson3.databind)
    testRuntimeOnly(libs.logback.classic)
}
