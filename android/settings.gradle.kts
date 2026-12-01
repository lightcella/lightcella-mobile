pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal {
            content { includeGroupByRegex("org\\.gradle.*") }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "lightcella-android"
include(":core", ":app")
