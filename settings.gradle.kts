pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "malgyeol"

include(":app")
include(":app:e2e")
include(":core:common")
include(":core:audio")
include(":core:database")
include(":core:document")
include(":core:engine")
include(":core:export")
include(":core:importer")
include(":core:inference")
include(":core:modelmanager")
include(":core:processing")
include(":core:ui")
include(":feature:export")
include(":feature:home")
include(":feature:recording")
include(":feature:transcript")
include(":feature:settings")
include(":feature:update")
