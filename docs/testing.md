# Testing

Most tests are small and run on the JVM; few need Android, and none need a device.

## Where a test goes

- **`core`, plain JUnit.** Anything that does not need Android: the upload protocol, pairing, hashing, retries,
  the backup runner. This is where most tests are.
- **`app`, plain JUnit.** Decisions the app makes, written as functions that take values and return values
  (`problemOf`, `checkedProblem`, `Scheduler.nextRunMinutes`). When new logic sits inside code that talks to
  Android, move the decision out into such a function first, and test that.
- **`app`, Robolectric.** Code whose job is to call Android: notifications, SharedPreferences, the SQLite database,
  WorkManager and JobScheduler, ViewModels, and a few Compose screens for what the user does on them (selecting
  in a folder's grid, the first screen). One test per wiring is enough when the decision behind it is tested above.
- **Not tested here.** The camera and QR scan, the Quick Settings tile, phone makers' battery settings, and the
  look of screens. Those are checked on a phone before a release.
- **`app/src/androidTest`, benchmarks.** Measurements on a phone, not tests: they assert nothing, and CI only compiles
  them. They run on the `benchmark` build type: not debuggable, which would slow Compose many times over, not shrunk,
  and installed beside the app, as `com.lightcella.app.benchmark`, so they never touch its data.

## How

- **Fakes, not mocks.** MockWebServer for the server, an in-memory store for the database in `core`, MediaStore
  as a SQLite table (`FakeMediaStore`), Robolectric's own Context and SharedPreferences, WorkManager's test mode. No
  mocking library.
- **No sleeping, no real threads.** A ViewModel gets the test's dispatcher (`MainDispatcherRule`) as its `io`
  dispatcher, and the test runs what is queued with `runCurrent()`. WorkManager runs with a `SynchronousExecutor`.
- **One Android version.** Robolectric runs SDK 36 (`app/src/test/resources/robolectric.properties`). A test that
  covers older behaviour says so with `@Config(sdk = [...])`, and that version's framework is added to the list in
  `app/build.gradle.kts`.
- **Verified dependencies.** Gradle resolves the Android framework Robolectric runs and checks it like any other
  dependency; Robolectric itself stays offline.
- **A bug gets a test that fails before the fix.** A new test is also seen failing once, by breaking the code it
  guards, before it is trusted.

## Benchmarks

With a phone connected over adb, from `android/`:

```bash
./gradlew :app:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.items=200000
adb logcat -d -s FolderScreensBenchmark
```

`FolderScreensBenchmark` fills the benchmark app's database with `items` records and logs, for the folders list and
the largest folder, the time from the read to the first frame and the Java heap it takes. Gradle uninstalls it after the run.
