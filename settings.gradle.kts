pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "vapor-agent"
include(":vapor-core")
include(":vapor-provider")
include(":vapor-orchestrator")
include(":vapor-web")
include(":vapor-knowledge")
include(":vapor-browser-bridge")
include(":vapor-mcp")
include(":vapor-data")
include(":vapor-android")
include(":app")