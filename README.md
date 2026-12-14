# Lightcella for Android

[![License](https://img.shields.io/badge/license-AGPL--3.0-blue.svg)](LICENSE)

The Android app for [Lightcella](https://github.com/lightcella/lightcella). It backs up the photos and videos on
your phone to your Lightcella server.

Download the APK from [the releases](https://github.com/lightcella/lightcella-mobile/releases).

## Features

- Backs up new photos and videos in the background
- Sends the original files, and skips the ones already on the server
- Resumes large uploads after a lost connection
- Wi-Fi only by default
- Choose which folders to back up
- Never deletes anything, on the phone or on the server
- Works without Google Play services

Needs Lightcella 0.4.0 or newer and Android 8 or newer.

## Checking a download

Every release is signed with the same key. Its certificate's SHA-256 is:

```
95:06:23:A3:89:8F:98:5F:24:F9:92:86:5D:0A:44:16:A8:57:59:DA:03:13:68:8F:CC:D9:0F:25:E0:15:DA:1B
```

`apksigner verify --print-certs lightcella-<version>.apk` prints it, in lower case and without the colons.

## Getting help

Questions are welcome on the [Lightcella Discord](https://discord.gg/7PwU6Xtwp5). Bug reports go to
[the issues](https://github.com/lightcella/lightcella-mobile/issues). A problem with the server or the web app goes to
[Lightcella's](https://github.com/lightcella/lightcella/issues).

## License

[AGPL-3.0](LICENSE)
