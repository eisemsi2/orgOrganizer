// Read model of the org graph (nodes, holders, bindings, charters). Graph editing comes later.
plugins {
    id("orgask.java-conventions")
}

dependencies {
    api(project(":platform-core"))
    api(libs.spring.jdbc)

    testImplementation(project(":test-support"))
    testImplementation(project(":persistence"))
}
