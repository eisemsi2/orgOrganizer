package com.orgask.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Module boundaries. See docs/architecture.md section 8 and ADR-0012/0013. */
@AnalyzeClasses(packages = "com.orgask", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule coreHasNoDependenciesBeyondTheJdk = noClasses()
            .that().resideInAPackage("..orgask.core..")
            .should().dependOnClassesThat().resideOutsideOfPackages("..orgask.core..", "java..")
            .because("platform-core holds plain domain primitives shared by every module");

    @ArchTest
    static final ArchRule spiceDbTypesStayInTheSpiceDbPackage = noClasses()
            .that().resideOutsideOfPackage("..authz.spicedb..")
            .should().dependOnClassesThat().resideInAnyPackage("com.authzed..", "io.grpc..", "com.google.protobuf..")
            .because("application code depends on the Authorizer interface, never on SpiceDB (ADR-0008)");

    @ArchTest
    static final ArchRule authzApiDoesNotDependOnItsImplementations = noClasses()
            .that().resideInAPackage("com.orgask.authz")
            .should().dependOnClassesThat().resideInAnyPackage("..authz.sync..", "..authz.spicedb..");

    @ArchTest
    static final ArchRule temporalStaysInOrchestration = noClasses()
            .that().resideOutsideOfPackages("..orgask.orchestration..", "..orgask.app")
            .should().dependOnClassesThat().resideInAPackage("io.temporal..")
            .because("workflows are an implementation detail of orchestration (ADR-0007)");

    @ArchTest
    static final ArchRule orchestrationApiIsFreeOfTemporalExceptWiring = noClasses()
            .that().resideInAnyPackage("..orchestration.routing..", "..orchestration.aggregation..",
                    "..orchestration.agents..", "..orchestration.notify..", "..orchestration.hold..",
                    "..orchestration.draft..", "..orchestration.charters..")
            .should().dependOnClassesThat().resideInAnyPackage("io.temporal..", "..orchestration.workflow..")
            .because("routing, aggregation, agents, notifiers, holds, drafts and the charter review are plain code, testable "
                    + "without Temporal");

    @ArchTest
    static final ArchRule theCharterReviewCannotAskAnyone = noClasses()
            .that().resideInAPackage("..orchestration.charters..")
            .should().dependOnClassesThat().resideInAnyPackage("..orgask.persistence..", "..orgask.authz..", "java.sql..",
                    "javax.sql..", "org.springframework..", "..orchestration.notify..", "..orchestration.agents..",
                    "..orchestration.draft..", "..orchestration.hold..")
            .because("a review creates no case, task or message: it can reach a model and nothing else (ADR-0028)");

    @ArchTest
    static final ArchRule graphReadModelDependsOnNoOtherModule = noClasses()
            .that().resideInAPackage("..orgask.graph..")
            .should().dependOnClassesThat().resideInAnyPackage("..orgask.authz..", "..orgask.orchestration..",
                    "..orgask.persistence..", "..orgask.app..");

    @ArchTest
    static final ArchRule orgSetupDependsOnlyOnTheDatabase = noClasses()
            .that().resideInAPackage("..orgask.setup..")
            .should().dependOnClassesThat().resideInAnyPackage("..orgask.authz..", "..orgask.orchestration..",
                    "..orgask.graph..", "..orgask.llm..", "..orgask.app..")
            .because("an org file becomes rows; the outbox tells SpiceDB, and nothing has to run for it (ADR-0027)");

    @ArchTest
    static final ArchRule onlyTheLlmModuleUsesTheOpenAiSdk = noClasses()
            .that().resideOutsideOfPackage("..orgask.llm..")
            .should().dependOnClassesThat().resideInAPackage("com.openai..")
            .because("provider SDK types stay behind LlmClient, so providers can be swapped (ADR-0019)");

    @ArchTest
    static final ArchRule llmModuleDependsOnNoOtherModule = noClasses()
            .that().resideInAPackage("..orgask.llm..")
            .should().dependOnClassesThat().resideInAnyPackage("..orgask.authz..", "..orgask.orchestration..",
                    "..orgask.persistence..", "..orgask.graph..", "..orgask.app..")
            .because("the llm module only talks to models; callers decide what to ask and what to do with answers");

    @ArchTest
    static final ArchRule onlyTheSlackModuleUsesTheSlackSdk = noClasses()
            .that().resideOutsideOfPackage("..orgask.channel.slack..")
            .should().dependOnClassesThat().resideInAPackage("com.slack.api..")
            .because("Slack types stay in the channel-slack module behind our own seams (ADR-0020)");

    @ArchTest
    static final ArchRule onlyTheToolsModuleUsesTheMcpSdk = noClasses()
            .that().resideOutsideOfPackage("..orgask.tools.mcp..")
            .should().dependOnClassesThat().resideInAPackage("io.modelcontextprotocol..")
            .because("MCP types stay in the tools-mcp module behind the ToolGateway seam (ADR-0025)");

    @ArchTest
    static final ArchRule theToolsModuleUsesOnlyTheAgentSeam = noClasses()
            .that().resideInAPackage("..orgask.tools.mcp..")
            .should().dependOnClassesThat().resideInAnyPackage("..orgask.persistence..", "..orgask.authz..",
                    "..orgask.graph..", "..orgask.llm..", "..orgask.app..", "..orchestration.workflow..", "io.temporal..")
            .because("tools-mcp only reaches tool servers: who may call what, as whom, is decided by orchestration (ADR-0025)");

    @ArchTest
    static final ArchRule onlyTheAppDependsOnTheToolsModule = noClasses()
            .that().resideOutsideOfPackages("..orgask.tools.mcp..", "..orgask.app..")
            .should().dependOnClassesThat().resideInAPackage("..orgask.tools.mcp..")
            .because("the core reaches tools only through ToolGateway; the app wires the MCP implementation");

    @ArchTest
    static final ArchRule onlyTheAppDependsOnChannels = noClasses()
            .that().resideOutsideOfPackages("..orgask.channel..", "..orgask.app..")
            .should().dependOnClassesThat().resideInAPackage("..orgask.channel..")
            .because("channels are adapters at the edge: the core never knows which chat tool is in use (ADR-0020)");

    @ArchTest
    static final ArchRule persistenceDoesNotDependOnAuthz = noClasses()
            .that().resideInAPackage("..orgask.persistence..")
            .should().dependOnClassesThat().resideInAPackage("..orgask.authz..");

    @ArchTest
    static final ArchRule onlyTheAppUsesSpringBoot = noClasses()
            .that().resideOutsideOfPackage("..orgask.app..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.boot..")
            .because("library modules stay framework-light so they can be tested and reused without Boot");

    @ArchTest
    static final ArchRule communityEditionNeverDependsOnEnterprise = noClasses()
            .that().resideOutsideOfPackage("..orgask.ee..")
            .should().dependOnClassesThat().resideInAPackage("..orgask.ee..")
            .because("the Apache-2.0 core must build and run without ee/ (ADR-0013, ADR-0014)");
}
