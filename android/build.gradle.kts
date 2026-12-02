plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// ktlint runs from its own CLI artifact rather than a third-party Gradle plugin. It reads .editorconfig.
val ktlint by configurations.creating {
    attributes {
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED))
    }
}

dependencies {
    ktlint(libs.ktlint.cli)
}

val ktlintSources = listOf("**/src/**/*.kt", "**/*.kts", "!**/build/**")

tasks.register<JavaExec>("ktlintCheck") {
    group = "verification"
    description = "Checks Kotlin code style."
    classpath = ktlint
    mainClass = "com.pinterest.ktlint.Main"
    args = ktlintSources
}

tasks.register<JavaExec>("ktlintFormat") {
    group = "formatting"
    description = "Fixes Kotlin code style where it can."
    classpath = ktlint
    mainClass = "com.pinterest.ktlint.Main"
    args = listOf("-F") + ktlintSources
}
