# Releasing

A tag `android-v<version>` runs the *Android release* workflow:
- **Checks:** the tests, lint, and that the tag, `versionName` and `versionCode` agree.
- **Build:** builds the APK twice and checks both are the same.
- **Sign and publish:** once approved, signs it and publishes it on GitHub Releases, with notes made from the `feat:`
  and `fix:` commits since the last tag.

## Steps

1. Check on a phone what the tests do not cover (below), with a debug APK from CI.
2. Bump the version in `android/app/build.gradle.kts`, in one commit `chore: release <version>`:
   `versionName` is the version, and `versionCode` follows it, 1.2.3 being 10203 (the workflow checks it).
3. Merge it into `main` and wait for CI.
4. Tag that commit and push the tag: `git tag android-v<version> && git push origin android-v<version>`.
5. Approve the `publish` job in the Actions tab once the build job has passed.
6. Read the release on GitHub: the notes, and that the certificate SHA-256 is the one in the README.

The notes say which API contracts the app speaks. If that changed since the last release, say in the notes which
Lightcella server versions it needs.

## On a phone before a release

- Pair with a QR code, and with a code typed in.
- The first backup, then a new photo, backed up without opening the app.
- The Quick Settings tile: pause and resume.
- An update over the last release's APK: still connected, nothing sent twice.
- On a Xiaomi or Samsung phone, a day later: backups still ran.

## The signing key

Every update must be signed with the same key. A lost key means users cannot update; they would have to uninstall,
and connect again. A leaked key lets someone else sign an update the phone accepts.

- **Making it, once.** On the maintainer's own computer, with a long generated password:
  `keytool -genkeypair -keystore lightcella-release.jks -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 10000 -alias lightcella -dname "CN=Lightcella"`.
  PKCS12 has one password for the store and the key.
- **Where it lives.** In the maintainer's password manager: the `.jks` file, the password, the alias, and the
  certificate's SHA-256 (`keytool -list -v -keystore lightcella-release.jks`). No other copy stays on a computer.
- **A second copy.** Offline, away from the password manager, for the day it cannot be opened. The `.jks` is already
  encrypted by its password; keep the password apart from it.
- **What CI holds.** The repository's `release` environment holds three secrets: `ANDROID_KEYSTORE_BASE64`
  (`base64 < lightcella-release.jks | tr -d '\n'`), `ANDROID_KEYSTORE_PASSWORD` and `ANDROID_KEY_ALIAS`. The
  environment needs a maintainer's approval, and deploys only from tags matching `android-v*`. The password manager
  stays the original: if the secrets are lost, they are set again from it.
- **If it leaks.** APK Signature Scheme v3 can move the app to a new key (`apksigner rotate`, then sign with the
  lineage), which phones on Android 9 and later follow. Android 8 keeps trusting only the old key.
- **Before the first release.** Publish the certificate's SHA-256 in the README, and register it with
  `com.lightcella.app` for Android developer verification.
