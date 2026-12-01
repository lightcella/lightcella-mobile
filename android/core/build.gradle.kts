plugins {
    alias(libs.plugins.kotlin.jvm)
}

// The app runs this code on Android 8, which has little of the Java API beyond version 8, and nothing else would
// catch a call to a newer JDK method before a phone does.
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8
        freeCompilerArgs.add("-Xjdk-release=1.8")
        allWarningsAsErrors = true
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

dependencies {
    api(libs.okhttp)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}

// Test vectors shared with the server, at the repository root so the iOS app can use them too.
val testdata = rootProject.layout.projectDirectory.dir("../testdata")
tasks.test {
    inputs.dir(testdata).withPropertyName("testdata").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("lightcella.testdata", testdata.asFile.absolutePath)
}
