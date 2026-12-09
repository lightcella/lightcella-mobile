plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.lightcella.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.lightcella.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 100
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // Installed beside the release app, not over it: its own id, so its own data, and its own name
        // (src/debug/res), so the two icons can be told apart.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // For the benchmarks in androidTest, run on a phone (docs/testing.md): not debuggable, as debugging slows
        // Compose many times over, and installed beside the app, whose database they would otherwise replace. Not
        // shrunk: R8 would remove or rename what the tests call and the app does not.
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    testBuildType = "benchmark"

    buildFeatures {
        compose = true
    }

    // Robolectric reads the app's resources and manifest (docs/testing.md).
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        // targetSdk stays one below the latest until the app asks for the local network permission
        // that Android 17 requires for LAN servers (docs/adr/0001-architecture.md).
        disable += "OldTargetApi"
    }

    // F-Droid refuses the encrypted dependency list AGP adds to an APK by default.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

// Robolectric would download the Android framework itself when a test starts, past Gradle's dependency verification:
// Gradle resolves it here instead, and Robolectric is kept offline. One configuration per Android version: in a single
// one, Gradle would keep only the newest version of the module.
val robolectricDir = layout.buildDirectory.dir("robolectric")

val robolectricJars =
    tasks.register<Sync>("robolectricJars") {
        listOf(libs.robolectric.android28, libs.robolectric.android33, libs.robolectric.android36).forEach {
            from(configurations.detachedConfiguration(dependencies.create(it.get())))
        }
        into(robolectricDir)
    }

tasks.withType<Test>().configureEach {
    dependsOn(robolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.path)
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.work.runtime)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)
    implementation(libs.coil.compose)
    implementation(libs.paging.compose)
    implementation(libs.core.ktx)
    // Compose rules for Android Lint: modifier parameters, state hoisting, stability, naming.
    lintChecks(libs.compose.lint.checks)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    "benchmarkImplementation"(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.junit)
}
