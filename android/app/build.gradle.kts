plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.lightcella.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lightcella.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(project(":core"))
}
