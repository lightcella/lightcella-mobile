# 0002: How a photo is told from another across scans

## Status

Proposed (2026-12-08).

## Context

A scan lists the photos and videos in MediaStore and brings the backup records in step with them. A record has to
stay with its photo, with what is known of it (the content hash, whether it was sent, a pick made by hand, when it
was first seen), and a new photo must never be taken for one already backed up: that would skip it for good.

What MediaStore gives, and what is known of it:

- **`_id`** is the key of a row. The Android guide says nothing about whether it is stable or can be reused. In
  MediaProvider the files table is declared `_id INTEGER PRIMARY KEY AUTOINCREMENT`, so within one database an id is
  not given to another file. When the database is built again, numbering starts over (the provider keeps a next row
  id on the device to carry on from, which was read in a summary only, not verified).
- **`MediaStore.getVersion()`** (Android 10+) "changes whenever the media store changes substantially". The guide
  says to resync a cache of URIs or data when it differs. Below Android 10 there is none, so a rebuilt index there
  cannot be seen.
- **Generations** (Android 11+, `generation_modified`) go up only while the version stays the same, and are more
  robust than the dates, which change with `setLastModified()` or the clock.
- **One counter for every external volume.** `getGeneration()` and `getVersion()` take a volume, but MediaProvider
  answers both from the database the volume is in, and the phone's storage and every SD card are in one,
  `external.db` (`getDatabaseForUri`; the generation is a single row of `local_metadata`). Read in the
  `android11-release`, `android12-release` and `main` sources, not measured on a phone (issue #8).
- **`DOCUMENT_ID`, `INSTANCE_ID`, `ORIGINAL_DOCUMENT_ID`** are read from XMP metadata inside the file, and are null
  when it has none. They are not assigned by the system.
- **Other apps.** Immich keys a local photo by `_id`, with the version and a generation per volume; Nextcloud keys it
  by path and modification time and does not use MediaStore ids. Neither was seen checking that an id still holds
  the same file.

## Decision

1. **A record is keyed by the MediaStore id** (`media_id` is the primary key), and the id is trusted for as long as
   the index version is the one the last scan stored. A change of version, with or without generations, starts a
   full listing.
2. **Each listing checks what is at an id against its record.** With the size and modification time of the record, it
   is the same bytes (a rename, a changed tag): kept with its record. With the same name but other bytes, the photo
   was edited: a new record that keeps its first-seen time and pick, to be sent again. Otherwise another file took the
   id: a new record.
3. **A file is followed to another id** (the record of the same name, size and modification time goes with it, hash
   and pick included) **only where ids may have been given out again**: on a first scan with records stored, on a
   changed index version, and at every full listing below Android 11, where a rebuilt index cannot be seen. On
   Android 11+ with the version as it was, ids are not reused, so a file that gets a new id is a new item.
4. **Nothing else is used as identity.** Not the path, which changes when a file is moved; not the XMP ids, which
   most photos probably do not carry (not measured); not the content hash, which takes reading every file.

## Consequences

- The daily listing on Android 11+ keeps no key per stored record and writes page by page, so its memory does not
  grow with the library (issue #3).
- A file that comes back under a new id in the same index becomes a new record: its hash, first-seen time and pick are
  lost, it is hashed again, and the server is asked about the hash before anything is sent, so it is not stored
  twice. Two cases are known:
  - An app that deletes a file and adds it again.
  - A move between volumes (phone storage and an SD card), which always gives the file a new id, as the other
    volume has its own rows.

  A photo set to never be backed up goes back to the rule of its folder, so one moved into a folder that is backed up
  would be sent. A moved photo that was already sent is not sent again. This is accepted for now; how often it happens
  was not measured. Restoring the match for new items only, by an indexed lookup of name, size and modification time,
  would keep the memory of the daily listing flat but needs a new index in the database.
- Where files are followed, the changed records and a key per stored record are held in memory until the listing
  ends, since a record may be taken by an item of a lower id than its own.
- Media ids are taken to be unique across volumes, as the records' key already does.

## Not decided here

- A stronger check of what is at an id (the taken date, the XMP instance id). It would only matter if ids were
  reused within one index version, which the schema above rules out; it should be taken up if that is seen.
