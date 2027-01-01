// The deployable Spring Boot application (modular monolith, ADR-0012).
plugins {
    id("orgask.java-conventions")
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":platform-core"))
    implementation(project(":persistence"))
    implementation(project(":authz"))
    implementation(project(":graph"))
    implementation(project(":org-setup"))
    implementation(project(":llm"))
    implementation(project(":orchestration"))
    implementation(project(":channel-slack"))
    implementation(project(":tools-mcp"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(project(":test-support"))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.temporal.testing)
}

tasks.bootJar {
    // gRPC loads native code. Without this, Java prints four lines of warning into the output of the commands.
    manifest { attributes("Enable-Native-Access" to "ALL-UNNAMED") }
}
