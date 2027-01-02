# Resona

A local audio player and MP3 cover editor for Android 10 and newer. Choose the artwork yourself, preview it, then save it inside the song.

## Use

1. Tap **Add folder** on the empty screen or in the **+** menu. Leave **Include subfolders** on to scan the whole tree. Select a Music subfolder if Android restricts the storage root. For individual files, use **Choose audio files** and long-press to select several in Files.
2. Tracks appear in batches. Tap **View all N tracks** after importing to clear library search and open Tracks. Tap a song to queue the visible list in order. An import never starts playback or replaces the current queue.
3. Tap the pencil next to a track or **Find cover online** in Now Playing. Choose **Openverse** (the default) for openly licensed photos and illustrations, **Albums** for MusicBrainz and Cover Art Archive, **Commons** for Wikimedia Commons, **Wikipedia** for free images from English Wikipedia articles, or **Choose from device** for a local image. Albums checks both song and album titles when covers are missing. Review or edit the suggested terms and submit using the magnifier, keyboard Search or **Find cover online**.
4. Tap a result to preview it and review its source. Back returns to the results. Only **Save to MP3** replaces the embedded front cover. If the provider allows only reading, reselect a writable local copy or folder through Files.
5. Tap **Google Images** from any artwork tab to search in the browser. Long-press a picture you have permission to use, select **Copy image**, return to Resona and tap **Paste image**. If the browser only copies links, download the picture and tap **Choose downloaded image**. Review the preview before saving.
6. Tap the mini player to reopen Now Playing. Tap the lock icon there to open the optional lock player. Leave that screen open when locking the phone. Tap the artwork or title in the compact card to expand the spinning record. Back or **Collapse player** returns to the card. Android controls authentication and its own media card.

7. Swipe the spinning record left or tap the second dot to open lyrics. Timed lyrics follow playback. Tap a line to seek, scroll to browse, or tap **Follow song** to resume tracking. Swipe right to return to the record. Plain lyrics scroll manually.

Resona supports background playback, seeking, repeat, shuffle and favorites. The main player and optional lock player show album-tinted waves that react to the decoded audio. No microphone access is needed.

## App updates

Open **⋮ → App updates** in the library, or tap the update icon on the empty screen. **Check for updates** checks the latest stable release from haider-9/resona on GitHub. **Auto-update** is off by default. Turning it on checks immediately and then once per day when opening or returning to Resona. It downloads newer builds on unmetered connections. You can also download manually. There is no always-running update service.

Tap **Install update** and approve the Android installation prompt. If Android asks, allow installs from Resona. Updates must use the same application ID and signing certificate, a higher version code, and a newer three-part version name. Upload both the signed APK and its matching SHA-256 file to a stable GitHub release using the existing publisher. A branch push or tag alone is insufficient. Older versions without the updater require one manual installation first.

## Audio formats

Use **Choose audio files** for individual tracks, or **Manage folders → Rescan** to find additional formats in existing folders. Resona accepts audio-only files such as MP3, M4A, M4B, AAC, FLAC, WAV, Ogg Vorbis, Opus, WebM, Matroska audio and AMR. Actual playback depends on the container, codec and device decoder. See [Media3 supported formats](https://developer.android.com/media/media3/exoplayer/supported-formats).

Mix formats in the same playlists and queues. Existing embedded artwork can appear for any format Android can read. The pencil and **Save to MP3** remain exclusive to MP3 tracks.

## Library

Swipe between Favorites, Playlists, Tracks, Albums, Artists, Folders, Genres and Composers. Open the three-dot menu and choose **Manage tabs** to hide or restore the last five categories. The magnifying glass searches the library. Online artwork search is separate and lives behind the pencil on each track.

In Playlists, use **Create playlist** to name a playlist and select tracks. Inside a playlist, the pencil edits membership and the trash icon removes the playlist without deleting audio files. Play all and shuffle use the current list. Files with missing metadata or a provider that conceals the folder appear in the associated Unknown group.

### Rescans and access

Open **+ → Manage folders** to see source names, counts and scan status. Tap **Rescan** after adding, editing or moving songs. **Reconnect** asks for the same folder again if Android revokes permission. Reselect individual audio files through **Choose audio files**. A temporary grant can expire after restarting. A single folder grant is preferable for large collections.

**Cancel** keeps completed batches. After an interruption or a partial scan, reconnect storage and rescan. An unexpectedly empty scan keeps the cached tracks as a safeguard against disconnected storage. **Remove from library** unlinks a folder without deleting audio or playlist references. Tracks also imported directly or through another selected folder stay available.

The first launch upgrades the previous saved library to a local SQLite index in one transaction, retaining the old preferences and stable track IDs. Later launches read cached tracks without walking the folders. Do not clear app data or uninstall to migrate.

## Organic waves

Open Appearance in the library, then choose **Off**, **15**, **30** (default) or **60** FPS. Adjust sensitivity, glow, reach and speed and tap **Apply**. Settings are shared by both players. Off uses a static glow. Battery Saver and disabled system animations also use the static glow.

In Now Playing and the expanded lock player, the album label rotates inside a grooved vinyl disc. Rotation follows the wave speed and stops on pause, in Battery Saver, or when motion is disabled. Bass pulses expand the contours, midrange energy changes their movement and high frequencies add smaller ripples. The waves retract on pause. Analysis runs only for a visible, active player. Standard mono and stereo 16-bit PCM playback drives the effect. Other output formats use gentle motion. Android's own media notification keeps its system appearance.

[View the original lock-screen concept](design/lock-player.png). The player draws three moving contours with a hardware-accelerated gradient and includes a Close button. The image is a design mockup.

## Files and privacy

- While the lyrics page is open, Resona looks up each song on LRCLIB using the title, artist and, when available, album and duration. Missing tags can be entered manually. Results are cached in memory.
- Only selected documents are opened. Playback and local artwork work offline. Submitting a search sends the displayed terms to the selected provider. The Google Images button sends them to Google in the browser. Resona reads the clipboard only on Paste image and accepts local content URIs, never pasted web addresses. Library filtering stays on the phone. Audio files are never uploaded.
- Searches can include incomplete listings. The preview links to the image source so you can check the terms of use.
- Editing briefly pauses playback. The app makes a private backup, stages the edit, and verifies the saved file against the staged copy. If interrupted, use **Restore original** before editing again. If needed, tap **Reconnect** there to reselect the original writable location. Keep independent backups of important tracks. Uninstalling or clearing app data deletes any pending recovery copy.
- Use untagged MP3s or standard ID3v2.3 and v2.4 files. Unsupported tag flags, malformed frames, and tags over 16 MiB are rejected. The writer preserves other frames and the original audio stream. Selected images are limited to 16 MiB and scaled down to at most 1200 pixels on the longest side. Some other players may cache older artwork.

## Build and test

Use JDK 17 and the Android SDK with platform 35. Open the project in Android Studio or set ANDROID_HOME and run:

```sh
./gradlew :app:assembleDebug
./tests/check.sh
./tests/regression.sh
```

The debug APK goes to `app/build/outputs/apk/debug/`. The standalone metadata and wave tests require a JDK, FFmpeg and ffprobe. They check audio-band separation, timing, waveform bounds and pause behavior with synthetic signals. The metadata tests use generated silence and solid-color images and compare the audio stream, front and back covers, and metadata before and after edits.

The offline regression script uses the Kotlin compiler, AndroidX Activity, coroutines and JSON jars from the Gradle cache after resolving the app and Android lint tools. It requires JDK 17, SDK 35, unzip and FFmpeg. It exercises the actual AndroidX picker contract with test doubles, recursive scanning, persistence round trips, filtering and queue order, provider responses, rate limits and interrupted edits. It never opens the phone library.

On Android 10 and a recent Android version, also check Files grants after reboot, USB or SD disconnection, rotation and cancellation during playback, Next and Previous in each view, live artwork searches and a save to a disposable writable MP3. Check the read-only explanation with a provider that denies writes.

## Local release on Linux x86-64

Run `./build-local.sh` to install missing build tools, build and sign the APK, and verify it. The signed APK and SHA-256 file are in `release/`. Keep the signing key and password outside Git.

Run `./publish.sh --local` from a clean main branch to verify the existing APK and checksum, push main and the version tag, and attach both files to a GitHub release. This command uses the local build and does not wait for a CI runner. Run the build again if you change the app before publishing.

## Publish version 0.1.2 through GitHub Actions

On a connected Linux machine, use Git, a JDK 17 or newer, GitHub CLI authenticated for haider-9/resona with workflow and release access, OpenSSL, curl and sha256sum. GitHub Actions must be enabled. From the committed main branch run:

```sh
./publish.sh
```

This pushes main to haider-9/resona, waits for the matching Android workflow, downloads the unsigned APK, signs and verifies it locally, pushes the version tag and creates the GitHub release with an APK and checksum. It will stop if the build fails. No local Android SDK is needed for this route.

The publisher creates a private key and password under `$XDG_DATA_HOME/resona-signing` (default `~/.local/share/resona-signing`) on first use. **Back up both files securely** and keep them out of Git. Updates must use the same signing key.
