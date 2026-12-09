// Shared build conventions for every Java module.
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    `java-library`
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun lib(alias: String) = libs.findLibrary(alias).get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    val springBootBom = platform(lib("spring-boot-dependencies"))
    implementation(springBootBom)
    annotationProcessor(springBootBom)
    testImplementation(springBootBom)

    testImplementation(lib("junit-jupiter"))
    testImplementation(lib("assertj-core"))
    testRuntimeOnly(lib("junit-platform-launcher"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial", "-Werror"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Integration tests need Postgres and SpiceDB: Testcontainers (Docker) or ORGASK_TEST_* env vars.
    // They are skipped when neither is available, unless ORGASK_REQUIRE_INTEGRATION=true (CI).
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
