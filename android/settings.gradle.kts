pluginManagement {
    repositories {
        google()
        // Google's copy of Maven Central, first: Gradle stops at Central's rate limit (429) instead of moving on.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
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
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "lightcella-android"
include(":core", ":app")
