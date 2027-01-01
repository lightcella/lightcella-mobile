# 0001: Architecture of the Android app

## Status

Proposed (2026-12-01).

## Context

The app backs up the photos and videos on an Android phone to the user's Lightcella server. It does nothing else:
the web app is where photos are viewed, and nothing is deleted on the phone or on the server.

The server side is on master of lightcella/lightcella. The titles in italics are its ADRs.

- Device passwords (`lcdav_...`) authenticate the upload API and `GET /api/v1/capabilities` (*WebDAV accepts only
  WebDAV passwords*, *The upload API accepts WebDAV passwords*).
- The content hash is SHA-256 over the SHA-256 of 4 MiB leaves. The client's hash is a hint, the server's is used
  (*Content hash is a flat hash of 4MiB chunk hashes*, *Upload identity is the hash of the bytes as received*,
  *Streamed uploads are hashed as they stream in*).
- Uploads are sent whole up to `max_single_request_size`, or as a resumable session (`Upload-Offset`,
  `Upload-Complete`). The client names the session, so the request that opens it can be sent again (*The client
  names the upload session it opens, so the request that opens it can be sent again*). A completing request sent
  again is answered as the first was (*An upload's staging row owns its share quota, and the server acknowledges
  only what it has stored*).
- An upload may name the phone folder it came from (`device_folder`, *An upload may name the folder it came from,
  and the upload pattern may use it*).
- `/uploads/check` answers `complete`, `blocked` or nothing per hash; a blocked file is refused with 409 (*Deleting
  for good asks whether the photo may be uploaded again*).
- A phone is paired with a code shown on the web and approved there (*A phone is paired with a code, and the pairing
  is approved on the web*).

## Decision

### 1. Repository and code

- One repository for the mobile apps. Android is in `android/`; an iOS app would go in `ios/`, in Swift. Shared at
  the root: `docs/`, `testdata/` (the server's content-hash vectors, with the server commit they came from),
  `scripts/` and the CI workflows, one per platform.
- `android/` is a Gradle project with two modules:
  - `core` (`com.lightcella.core`): plain Kotlin on the JVM, compiled against the Java 8 API so it runs on the
    minimum SDK. Everything that talks to the server or decides what to send. Tested with JUnit and MockWebServer.
  - `app` (`com.lightcella.app`): MediaStore, storage, scheduling, screens. One activity, no DI framework.
- Licence AGPL-3.0. Android Lint and Kotlin warnings are errors; ktlint checks style.

### 2. Platform

- Kotlin, Jetpack Compose with Material 3, Navigation Compose.
- Colours, type and shapes come from the web app's design tokens: dark by default, light when the system asks.
  Inter is bundled. Gold only on the primary button (one per screen), progress, a switch that is on, selection and
  the focus ring. Sentence case, one short line per message, details behind an (i).
- Application id `com.lightcella.app`. minSdk 26 (Android 8). targetSdk 36 until the local-network permission of
  Android 17 is handled (section 7). compileSdk follows the latest stable.

### 3. Connecting

The first screen offers three ways: *Scan QR code*, *Enter a code*, *Use a device password*. The app does not ask the
server whether it can pair; it tries.

- **Scan QR code.** CameraX and zxing-core, without Google Play services. The camera permission is asked only here.
  The QR must be `https://<server>/pair#<code>` (or `http://`); it is parsed with `HttpUrl` and refused if it has a
  user name, a query, a path not ending in `pair`, or a fragment that is not a valid code.
- **Enter a code.** Server address and code. The code is cleaned (dashes, spaces, case) and checked against the
  server's alphabet before anything is sent.
- **Confirm.** Shows the server as the app will reach it (`HttpUrl.host`, so an international look-alike shows as
  `xn--...`, and the port if not the default) and an editable name, prefilled with the phone model, cut to 64 bytes,
  without control or direction characters. The app first calls `GET /api/v1/auth/status` (see API contracts below).
  Then it claims the code.
  - 404 `unknown_code`: back to the code with "This code is wrong or has expired." The (i) says to decline any
    request the web app now shows, since someone else may have claimed the code.
  - 429: wait `Retry-After`, at most 60 s.
  - Any answer that is not the server's JSON (404 without a code, a redirect, a proxy's 401 or 403, a page):
    "This server cannot pair. Use a device password."
- **Waiting.** The four check digits, large. Poll every `poll_interval_seconds`, clamped to 5 to 60 s. 409 `too_many`:
  keep polling and say "Your account has 20 device passwords. Delete one in the web app." 404 `pairing_over`: back
  to the start with "This request ended. Try again." Each step gives up after 5 minutes measured with
  `elapsedRealtime`. The pairing id and poll secret are kept in `SavedStateHandle`, so the poll survives the
  process being killed while the user is in the browser.
- **The password from a pairing is stored as soon as it arrives**, with its name and expiry, using `commit()`. The
  server hands it out once, so it must not be lost. Backup is scheduled once the user has answered the first screen;
  the first run checks the server with `capabilities`, as every run does, and the home screen shows what it finds.
- **Use a device password.** Server address and password. The shape (`lcdav_`, length, checksum) is checked
  offline, then `capabilities` is called with it; a 401 is "This password is wrong, expired or deleted."
- **Address.** An address without a scheme is tried with `https://`. If the connection is refused, or something
  answers on that port without TLS, the app offers *Use http instead* with a warning ("Not encrypted (http). Use it
  only on your home network."). A certificate error never leads to that offer; the app says the certificate is not
  trusted. Nor is http offered for a server already reached over https, or for a QR that said https.
- **Later refusals** are shown on the home screen:

  | Answer | Line | Action |
  |---|---|---|
  | 401 from the server, before expiry | This phone is no longer connected. | Connect again |
  | 401 from the server, after expiry | The connection expired. | Connect again |
  | 403 | This account cannot upload. | |
  | `no_default`, `target_*` | Choose an upload folder in the web app. | |
  | `uploads_paused` | Uploads are paused in the web app. | |
  | 507 | The server is full. | |

- *Disconnect* only forgets the password on the phone: a device password cannot delete itself. The app says to
  delete it in the web app too.
- Connecting again, to the same server or another, keeps what the user chose: folder rules, photos picked by hand and
  backup settings. What the server said is forgotten, so every item the rules take in is asked about again by its hash.
  The records themselves stay: *From now on* needs when each item was first seen.

### 4. Finding what to back up

- MediaStore is listed by `GENERATION_MODIFIED` on Android 11+, by `DATE_MODIFIED` or `DATE_ADDED` below. A full
  listing runs once a day and when the MediaStore version changes.
- A change with the same size and modification time is metadata only (a favourite, tags, an OS update filling
  columns): the stored hash and state are kept.
- Each item keeps its volume. Items count as gone only on a volume that is mounted, so an SD card taken out does not
  lose its records. Below Android 10 the volume is read from the file's path (an SD card's id, as Android 10+ names
  it).
- Below Android 10 the MediaStore version does not change when the index is rebuilt, so in a full listing an item
  whose id now holds another file takes the record of the same name, size and modification time, under whatever id it
  had. An id that holds a file of another name is a new file, first seen now.
- The original bytes are read: `setRequireOriginal` with `ACCESS_MEDIA_LOCATION`, and a media capabilities
  declaration (HEVC, HDR10, HDR10+, HLG, Dolby Vision) so Android 12+ does not transcode videos. Nothing is
  converted; motion photos and Ultra HDR images keep their extra parts.
- The device folder is `BUCKET_DISPLAY_NAME`.
- **Folder rules.** Each folder (by `BUCKET_ID`) is *Off*, *From now on*, *Since a date* or *Everything*.
  *Since a date* compares `DATE_TAKEN` (milliseconds; `DATE_ADDED` in seconds when empty). *From now on* records the
  items present when the rule is set (those a scan saw before it); anything added later is new. Items outside a rule
  stay in the store as excluded, so changing a rule needs no rescan. After connecting, the phone's own camera folder
  (`DCIM/Camera` on its main storage) is proposed as *Everything*; other folders, and folders made later, are *Off*
  until the user picks them. Choices kept from an earlier connection are shown instead.
- **The first screen.** After the permissions and the first listing, nothing is scheduled until the user answers the
  screen "Before the backup starts": the folders with their rules and sizes (chosen ones first, in an order fixed when
  the screen opens), *Use mobile data*, and the total the choices take in. Past 12 folders there is a search field,
  and pulling down lists the photos again, as on the Folders screen. *Start backup* begins the first backup. *Not
  now* keeps the choices and pauses backups (*Resume* on the home screen starts them), or, when nothing is chosen,
  leaves the home screen at "No folder chosen". Until it is answered (`setupDone`), no backup is queued, whatever
  the user changes; quitting meanwhile brings the screen back with the choices kept. *Reset to defaults*, shown when a
  choice or setting differs from a new install's, forgets them all.
- The store is SQLite behind the `BackupStore` interface in `core`. One instance per process, with write-ahead
  logging, shared by the worker and the screens.

### 5. Uploading

- Files are hashed on the phone, asked about in batches (`/uploads/check`, at most 100 hashes), and sent if neither
  `complete` nor `blocked`. Newest first, by date taken. Empty files are skipped: the server refuses them.
- A file up to `max_single_request_size` is sent whole; a larger one as a session in `recommended_chunk_size` parts,
  resumed from the server's offset. The session id and the returned `photo_id` are stored per item.
- The app names a session (`staging_id`, a random lowercase UUID) and stores the id before the request
  that opens it, so that request can be sent again: a lost answer, a stored id whose session the server does not have,
  a server error or a timeout keep the id, and the session is opened again under it. While another request holds the
  id (409 `session_busy`) it is asked again for up to two minutes, then left for the next run. An id the server has for
  another upload (422 `staging_id_in_use`) is replaced once. An answer naming another session is a server error.
- A session that has every byte (its `HEAD`, the answer to an opening, or 409 `upload_complete` to a part) is asked what
  became of them: its completing request is sent again with no body, which answers with
  the photo once it is filed. While it is being filed (409 `upload_complete` or `session_busy`) the file waits for the
  next run; the server settles the session within a day. A session gone meanwhile is asked about by its hash.
- `device_folder` is sent with every upload.
- A blocked file is a state, not an error. It is not retried, and is asked about again during later runs and when
  the user taps *Try again*.
- An edited photo has new bytes and is sent as a new photo. When the server supports it (lightcella/lightcella#1189),
  the app sends it with `group_with` set to the original's `photo_id`.
- **Retries.**
  - A busy server (503 with `Retry-After`, 429): wait what it asks, at most 60 s, at most 5 times.
  - A network error: up to 3 retries per run in total, with exponential back-off and full jitter (2, 8, 30 s at
    most). Retried: `capabilities`, `/uploads/check`, `HEAD` of a session, and a session's parts from the server's
    offset, and the request that opens a session under the app's id. Not retried in the same run: a whole file or the
    last part of a session once its body may have arrived, because the server could store it twice; the first request
    of a run when the server cannot be reached. OkHttp's own retry is turned off.
  - Three refusals in a row end the run without counting against the files.
  - A file that fails five runs is marked failed, and tried again after a week or when the server version or the
    password changes.
- Clients that carry a credential do not follow redirects. JSON answers are read up to 64 KiB. Capability values
  that are missing or not positive mean an unsupported server; large ones are clamped. A `staging_id` must be a
  lowercase UUID, as the server makes them. Screens show the app's own messages, not the server's text.
- API contracts. `auth/status` names the range of contracts the server serves, `api_contract: {min, max}`; the app
  has its own range (1..1 today). Ranges that meet: go on. A server whose min is above the app's max: "Update this
  app". A server whose max is below the app's min: "Update the server". No range: not a Lightcella server. A server
  raises its max when it breaks the API and serves the old contract beside the new one for a while; the app raises
  its min when it drops an old one. Additive changes (fields, codes, formats) keep the contract: the app ignores what
  it does not know. Each run keeps the server version from `capabilities`, shown in Settings and, as the last one
  seen, in a mismatch, since `auth/status` does not publish it.

### 6. When it runs

- Nothing runs when there is nothing to send. A run starts when MediaStore reports a new or changed photo or video
  (content-URI trigger, 30 s to 5 min after the change), or while files are waiting: then an hourly run repeats
  until the queue is empty.
- A new photo waits before it is sent, so one taken by mistake can be deleted: 15 minutes by default for everyone,
  one setting for all folders, never less than 5 s. It counts from the file's modification time, but no later than
  from when a scan first saw it, so a file copied in with an old date does not wait and one dated ahead of the clock
  does not wait for a date still to come. The trigger scans the photos itself and queues a
  run for when the first of those still waiting has waited enough, so a photo that must wait costs no request to
  the server, and a run queued for a photo that was deleted meanwhile is cancelled. A photo already hashed, with an
  upload to go on with, or picked by hand does not wait. *Back up now* (and every button that asks for a backup right
  away) stores the time of the tap: what was modified before it does not wait, what comes after still does.
- All runs go through one unique WorkManager queue, and one run at a time per process: *Back up now* on Android 14+
  is a separate job and waits for a run in progress. A run stops when the system asks and resumes from the server's
  offset next time. The server is contacted before the scan, so a run where it cannot be reached costs one request.
- A weekly job with no network re-arms the content trigger and records that the app was allowed to run. WorkManager
  re-arms the trigger at boot, but some phones (Xiaomi, Huawei, Oppo, Vivo) block that unless autostart is allowed.
- Constraints: unmetered network unless *Use mobile data* is on; battery not low, except for *Back up now*; an
  *Only while charging* setting, off by default.
- A *Minimum battery* setting, off by default (15–90 %), which *Back up now* ignores. WorkManager has no constraint
  for a level, so a run queued while the battery is under it, or that finds it under it when it starts or while it
  goes, is queued again for the charger, the one thing WorkManager can wait for that raises it. A run held for the
  charger goes without it only once the battery is 5 points over the minimum (`Battery.MARGIN`); on the charger it
  goes at the minimum, as a charge limit may keep the battery there. A full battery counts as charging. The margin
  keeps a battery that sits at the minimum from stopping and starting a run every few minutes. Android may call the
  phone charging where the battery does not (a charge limit under the minimum, a port too weak to charge): a run
  queued for the charger that still finds the battery under the minimum queues the next 30 minutes later, not at once.
  While a run is held for the charger a reading of the level is armed every 30 minutes, so that one charged elsewhere
  and then unplugged goes without it, at the time it had.
  The decisions are in `core` (`RunQueue.step`, which lists every state and event); `Scheduler` reads the queue,
  hands the decision the events, and applies what it answers, all from one thread (`QueueThread`), so two changes
  never interleave.

  ```mermaid
  stateDiagram-v2
      state queue <<choice>>
      state start <<choice>>
      [*] --> queue: a photo changed, or files are waiting
      queue --> Queued: over the margin or charging, or near the minimum with no run held
      queue --> ForCharger: under the minimum, or near it while a run is held
      Queued --> start: constraints hold
      ForCharger --> start: Android says charging
      ForCharger --> ForCharger: reading every 30 min, still not over the margin
      ForCharger --> Queued: reading every 30 min, over the margin (keeps its time)
      start --> ForCharger: under the minimum (after 30 min if it came from ForCharger)
      start --> Running: otherwise, or Back up now
      Running --> ForCharger: falls under the minimum (stop reason "battery")
      Running --> Queued: stopped by Android (its retry, its reason)
      Running --> queue: ended with files left (hourly, or when a photo has waited)
      Running --> [*]: ended with nothing left
      Queued --> [*]: paused, or nothing left to send
      ForCharger --> [*]: paused, or nothing left to send
  ```
- *Back up now* and the first backup after connecting run as a user-initiated data transfer job on Android 14+
  (`JobScheduler`, its own progress notification). Below Android 14 they start a normal run at once.
- A run's HTTP client is bound to the network the run was started for (Android 9+).

### 7. Notifications and status

- One channel, "Backup needs you", one notification at a time, removed when the cause is gone (a second, quiet
  channel carries the notification Android 14 requires while *Back up now* runs):
  - at once: the server refused the password, the account cannot upload, or the media permission was revoked;
  - after 24 hours of the same answer: no upload folder, uploads paused, server full;
  - when the weekly job has not run for 15 days.
- Never for a lost network, an unreachable or busy server, or a refused file.
- The home screen shows the last successful backup, counts by state, files not backed up with the reason, why the
  system last stopped a run, and a line when battery optimisation, the unused-apps restriction or autostart holds
  the app back, with a button to the setting.

### 8. Permissions, credentials, network

- `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` (13+), `READ_EXTERNAL_STORAGE` below, `ACCESS_MEDIA_LOCATION`.
  `READ_MEDIA_VISUAL_USER_SELECTED` is declared and never asked for, so "selected photos only" reads as denied, and
  the app asks for access to all photos instead of backing up a selection. `POST_NOTIFICATIONS` at setup. Camera
  only for scanning. `ACCESS_LOCAL_NETWORK` will be asked during connecting before targeting API 37.
- The server address, password, name and expiry are sealed with AES-GCM under a key in the Android Keystore and kept
  in the app's preferences. Backup and device-to-device transfer exclude the whole app.
- TLS trusts the system CAs and the CAs the user installed (`network_security_config`). No certificate pinning or
  trust on first use. Plain http is allowed after the warning; the network security config permits cleartext and
  the app's own check decides.
- The password field uses `KeyboardType.Password`, the screen sets `FLAG_SECURE`, and after a paste the app offers
  to clear the clipboard.

### 9. Releases and CI

- Signed APKs on GitHub Releases. Reproducible builds, so F-Droid can later ship the same signed APK. Google Play
  gets an app bundle from the same workflow, uploaded by hand, and signs with the same release key.
- The release key is kept outside the repository and backed up offline. CI signs only in a protected environment
  that needs approval, with APK Signature Scheme v3. The certificate's SHA-256 is published in the README and in
  each release. The developer and `com.lightcella.app` are registered for Android developer verification before
  the first release.
- CI runs on GitHub-hosted runners (`ubuntu-latest`, which has the Android SDK). A new push cancels the run in
  progress on a pull request; only `main` writes the Gradle cache.
- `main` requires CI to pass before a merge. A workflow skipped by a path filter never reports, and leaves a required
  check waiting, so the workflow always starts and its build job is skipped instead (a skipped job counts as passed) for
  draft pull requests and for changes outside `android/`, `testdata/`, `scripts/` and the workflows, found with
  `git diff` against the base. One last job, `android-ci`, needs the others and is the required check.
- CI on each pull request: `:core:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, ktlint, `:app:assembleDebug`.
  Gradle dependency verification, wrapper validation, minimal permissions. Only official actions
  (`actions/*` from GitHub, `gradle/actions` from Gradle), pinned by version tag; signing uses the SDK's `apksigner`
  and publishing uses the `gh` CLI, so no third-party action is needed. When `.github/` changes, actionlint and zizmor
  check the workflows; zizmor also holds them to that pinning rule (`.github/zizmor.yml`).
- Artifacts: a debug APK only when the workflow is run by hand on a branch, kept 1 day; test reports only when a job
  fails, kept 3 days. A tag publishes the release.
- The end-to-end test runs against a pinned server release that supports pairing (v0.4.0 or later).

## Server changes this depends on

- lightcella/lightcella#1182 (the *Add a phone* card and the `/pair` page), and release v0.4.0.
- A duplicate check at completion that also covers uploads still being filed.
  Without it, a whole file is not resent in the same run.
- lightcella/lightcella#1213 (the client names the upload session it opens, and `session_busy`).
- A completing request sent again is answered as the first, and 409 `upload_complete` (server ADR *An upload's
  staging row owns its share quota, and the server acknowledges only what it has stored*).
- Not required: lightcella/lightcella#1187 (scope of a paired password, self-delete, default expiry),
  lightcella/lightcella#1189 (edits as a display source), `Upload-Offset` on the 409 a PATCH gets while another
  request writes the same session. The pairing ADR names zxing-android-embedded for scanning; it
  should name CameraX and zxing-core.

## Not verified

- When MediaStore resets `DATE_ADDED`, and whether Android 8 and 9 fill `DATE_TAKEN` without EXIF.
- OkHttp's resend after a connection failure, and its handling of a 307 redirect.
- Android 16's job quotas, and whether transcoding is on by default.
- The size CameraX and zxing-core add after R8. F-Droid's acceptance.
- Binding the HTTP client to a network when the server is reached through a VPN.

## Consequences

- Two native apps if iOS comes, sharing the server contract and the test vectors, not code.
- Background backup depends on the phone letting the app run; the app shows when it does not, but cannot fix it.
- An edit is a second photo until the server supports versions.
