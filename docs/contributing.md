# Contributing to Lightcella for Android

## Setup

- JDK 21 (the app tests run Android 16 in Robolectric, which needs it)
- The Android SDK, with `ANDROID_HOME` set or `sdk.dir` in `android/local.properties`. Gradle downloads the
  platform it needs if its license is accepted (`sdkmanager --licenses`).
- A Lightcella server, 0.4.0 or newer, for trying the app.

Android Studio works too: open the `android/` folder.

## Build and test

From `android/`:

```bash
./gradlew :core:test :app:testDebugUnitTest       # unit tests
./gradlew :app:lintDebug ktlintCheck              # lint and code style
./gradlew :app:assembleDebug                      # app/build/outputs/apk/debug/app-debug.apk
./gradlew ktlintFormat                            # fixes what ktlint can
./gradlew :app:compileBenchmarkAndroidTestKotlin  # benchmarks, run on a phone (testing.md)
```

Which kind of test goes where is in [testing.md](testing.md); how to publish a release, in
[releasing.md](releasing.md).

CI runs all of the above on each pull request, and `main` needs it to pass. To get a debug APK for a branch from
CI, run the *Android CI* workflow by hand on it from the Actions tab.

The debug build installs beside the release app, not over it: it is `com.lightcella.app.debug`, named "Lightcella
(debug)", with its own data and its own connection to set up.

`core` holds the code that does not need Android (content hash, upload protocol, retries, pairing) and is tested on
the JVM. Keep Android types out of it.

## Dependencies

Versions live in `android/gradle/libs.versions.toml`. Gradle checks every downloaded file against
`android/gradle/verification-metadata.xml`, so after adding or updating a dependency, regenerate it and review the
diff. Run it from an empty Gradle cache, as CI has: Gradle records only the files it reads, and with a used cache
it can read a library's `.pom` where CI reads its `.module`. Keep the existing file: Gradle only adds to it, and an
entry no build reads costs nothing.

```bash
GRADLE_USER_HOME=$(mktemp -d) ./gradlew --write-verification-metadata sha256 :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug ktlintCheck :app:assembleBenchmarkAndroidTest
```

A new dependency needs a reason: what it saves over writing the code, how much it adds to the APK, and who
maintains it. No dependency on Google Play services.

To update Gradle itself:

```bash
./gradlew wrapper --gradle-version <version> --gradle-distribution-sha256-sum <sha256 of the bin.zip>
```

## Git workflow

One change per commit:

```
<type>: <short description>

<optional body explaining why>
```

Types: `feat`, `fix`, `refactor`, `docs`, `chore`, `test`.

## Code style

- ktlint, configured in `.editorconfig`. Lint and Kotlin warnings fail the build.
- Android Lint runs Slack's Compose rules too: a public composable that draws takes a `modifier: Modifier = Modifier`,
  the first optional parameter, and passes it to its root. Suppress a rule only where it is, with the reason.
- A comment says why, not what, and stays true when the code around it changes.
- Before building a screen or changing what users see, share a mockup or screenshot in the issue or pull request.
- Architecture decisions go in `docs/adr/`.
