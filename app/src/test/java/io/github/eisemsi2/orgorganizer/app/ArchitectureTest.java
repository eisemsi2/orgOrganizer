package io.github.eisemsi2.orgorganizer.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Module boundaries. See docs/architecture.md section 8 and ADR-0012/0013. */
@AnalyzeClasses(packages = "io.github.eisemsi2.orgorganizer", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule coreHasNoDependenciesBeyondTheJdk = noClasses()
            .that().resideInAPackage("..orgorganizer.core..")
            .should().dependOnClassesThat().resideOutsideOfPackages("..orgorganizer.core..", "java..")
            .because("platform-core holds plain domain primitives shared by every module");

    @ArchTest
    static final ArchRule spiceDbTypesStayInTheSpiceDbPackage = noClasses()
            .that().resideOutsideOfPackage("..authz.spicedb..")
            .should().dependOnClassesThat().resideInAnyPackage("com.authzed..", "io.grpc..", "com.google.protobuf..")
            .because("application code depends on the Authorizer interface, never on SpiceDB (ADR-0008)");

    @ArchTest
    static final ArchRule authzApiDoesNotDependOnItsImplementations = noClasses()
            .that().resideInAPackage("io.github.eisemsi2.orgorganizer.authz")
            .should().dependOnClassesThat().resideInAnyPackage("..authz.sync..", "..authz.spicedb..");

    @ArchTest
    static final ArchRule persistenceDoesNotDependOnAuthz = noClasses()
            .that().resideInAPackage("..orgorganizer.persistence..")
            .should().dependOnClassesThat().resideInAPackage("..orgorganizer.authz..");

    @ArchTest
    static final ArchRule onlyTheAppUsesSpringBoot = noClasses()
            .that().resideOutsideOfPackage("..orgorganizer.app..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.boot..")
            .because("library modules stay framework-light so they can be tested and reused without Boot");

    @ArchTest
    static final ArchRule communityEditionNeverDependsOnEnterprise = noClasses()
            .that().resideOutsideOfPackage("..orgorganizer.ee..")
            .should().dependOnClassesThat().resideInAPackage("..orgorganizer.ee..")
            .because("the Apache-2.0 core must build and run without ee/ (ADR-0013, ADR-0014)");
}
