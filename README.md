# listenbrainz-poweramp (fork)

A small Android app that records every Poweramp play in a local database and scrobbles it to
[ListenBrainz](https://listenbrainz.org). Fork of
[StratusFearMe21/listenbrainz-Poweramp](https://github.com/StratusFearMe21/listenbrainz-Poweramp)
(GPL-3.0), rewritten in plain Java.

## What changed from upstream
- **Uses what Poweramp sends.** Title, artist, album, duration, codec, bitrate, sample rate, rating and every other
  field in Poweramp's `TRACK_CHANGED` broadcast go into the listen (`additional_info.poweramp`). Upstream ignored the
  broadcast and parsed the file instead, which returned empty artist/title for Matroska (`.mka`) files.
- **Reads file tags itself, as a fallback and for extras.** A built-in Matroska tag reader (and `MediaMetadataRetriever`
  for other formats) adds album, album artist, genre, date, track number, ISRC and MusicBrainz IDs
  (`recording_mbid`, `release_mbid`, `artist_mbids`) when the file has them. Needs "All-files access" (optional).
- **Local log first.** Every counted play is stored in a SQLite database (including the raw broadcast extras) and
  uploaded from a queue with retry, so nothing is lost offline. One-tap JSON export.
- **No notification access, no media-session polling.** Only Poweramp's own API broadcasts.
- **Pause-aware counting.** A play counts after min(4 min, half the track) of actual playing time.
- Plays without artist or title are kept locally but not uploaded. Local file paths are never uploaded.
- No Gradle, no NDK, no Rust: `./build.sh` (aapt2 + javac + d8) builds a ~35 KB APK, even on a phone.
- New launcher icon (play arrow with headphones, original artwork).

## Setup
1. Install the APK, open it, paste your ListenBrainz user token (listenbrainz.org > Settings) and tap *Save and check token*.
2. Allow notifications (for the status icon), battery "don't optimise", and optionally All-files access.
3. Play something in Poweramp.

## Build
```sh
ANDROID_JAR=/path/to/android-34/android.jar D8_JAR=/path/to/build-tools/lib/d8.jar ./build.sh
```
Needs JDK 11+, `aapt`, `aapt2`, `zipalign`, `apksigner`. A debug keystore is created if none is given (`KEYSTORE=`).

Licence: GPL-3.0 (see `LICENSE`).
