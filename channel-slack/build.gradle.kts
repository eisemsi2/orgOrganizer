// Slack as a chat channel over Socket Mode (ADR-0020): asking with /orgask, answering from DMs, and the final
// answer back to the asker. Slack SDK types never leave this module (ArchUnit).
plugins {
    id("orgask.java-conventions")
}

dependencies {
    api(project(":orchestration"))
    implementation(libs.slack.bolt.socket.mode)
    implementation(libs.tyrus.standalone.client)
    implementation(libs.slf4j.api)

    testImplementation(project(":test-support"))
    testRuntimeOnly(libs.logback.classic)
}
