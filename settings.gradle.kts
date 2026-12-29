pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "orgask"

include(
    "platform-core",
    "persistence",
    "authz",
    "graph",
    "org-setup",
    "llm",
    "channel-slack",
    "tools-mcp",
    "orchestration",
    "test-support",
    "app",
)
