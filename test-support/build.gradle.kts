// Test infrastructure shared by all modules: Postgres and SpiceDB via Testcontainers or env vars.
plugins {
    id("orgorganizer.java-conventions")
}

dependencies {
    api(libs.junit.jupiter)
    api(libs.testcontainers)
    api(libs.spring.jdbc)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.postgresql)
    runtimeOnly(project(":persistence"))   // migrations on the classpath
}
