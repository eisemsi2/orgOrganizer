// Setting up the org from one YAML file (ADR-0027): read it, compare it with the database, apply the difference.
plugins {
    id("orgask.java-conventions")
}

dependencies {
    api(project(":platform-core"))
    api(project(":persistence"))
    implementation(libs.snakeyaml)

    testImplementation(project(":test-support"))
    testImplementation(project(":graph"))
}
