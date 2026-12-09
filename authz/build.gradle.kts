// Authorization: the Authorizer API, the SpiceDB implementation and the outbox relay.
plugins {
    id("orgorganizer.java-conventions")
}

dependencies {
    api(project(":platform-core"))
    api(project(":persistence"))
    implementation(libs.authzed)
    // authzed declares these as runtime-only, but its generated stubs expose their types
    implementation(libs.grpc.stub)
    implementation(libs.protobuf.java)
    implementation(libs.grpc.netty.shaded)
    implementation(libs.slf4j.api)

    testImplementation(project(":test-support"))
}

tasks.processResources {
    from(rootProject.layout.projectDirectory.file("authz/schema.zed")) {
        into("authz")
    }
}
