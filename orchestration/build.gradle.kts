// Case orchestration on Temporal (ADR-0007): routing, delegation, human tasks, aggregation.
plugins {
    id("orgask.java-conventions")
}

dependencies {
    api(project(":platform-core"))
    api(project(":persistence"))
    api(project(":authz"))
    api(project(":graph"))
    api(project(":llm"))
    api(libs.temporal.sdk)
    implementation(libs.slf4j.api)

    testImplementation(project(":test-support"))
    testImplementation(libs.temporal.testing)
    testRuntimeOnly(libs.logback.classic)
}
