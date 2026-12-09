// Database access helpers and the Flyway migrations (copied from db/migration).
plugins {
    id("orgorganizer.java-conventions")
}

dependencies {
    api(project(":platform-core"))
    api(libs.spring.jdbc)
    runtimeOnly(libs.postgresql)

    testImplementation(project(":test-support"))
}

tasks.processResources {
    from(rootProject.layout.projectDirectory.dir("db/migration")) {
        into("db/migration")
    }
}
