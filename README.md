# Resona

A local MP3 player and cover editor for Android 10 and newer. Choose the artwork yourself, preview it, then save it inside the song.

## Use

1. Tap **Choose MP3s** and select one or more tracks in the Android file picker. Use a writable local folder when editing.
2. Tap a song to play it and open Now Playing. Tap its pencil in the track list to change the cover.
3. Choose **Albums** to search MusicBrainz and the Cover Art Archive, **Images** to search Wikimedia Commons, or **Choose from device** to open a local picture. Use the magnifying glass or the keyboard search key to run a search.
4. Tap a result to preview the complete image. **Save to MP3** embeds it as a front-cover JPEG. Back returns to the results without changing the file.
5. Tap the bottom mini player to reopen Now Playing. Keep it open while locking the phone, then wake the display. Android controls authentication and the appearance of its own media card.

Resona supports background playback, seeking, repeat, shuffle and favorites. The main player and optional lock player show album-tinted waves that react to the decoded audio. No microphone access is needed.

## Library

Swipe between Favorites, Playlists, Tracks, Albums, Artists, Folders, Genres and Composers. Open the three-dot menu and choose **Manage tabs** to hide or restore the last five categories. The magnifying glass searches the library. Online artwork search is separate and lives behind the pencil on each track.

In Playlists, use **Create playlist** to name a playlist and select tracks. Inside a playlist, the pencil edits membership and the trash icon removes the playlist without deleting MP3s. Play all and shuffle use the current list. Files with missing metadata or a provider that conceals the folder appear in the associated Unknown group.

## Organic waves

Tap the equalizer icon in the library, then choose **Off**, **15**, **30** (default) or **60** FPS. Adjust sensitivity, glow, reach and speed and tap **Apply**. Settings are shared by both players. Off uses a static glow. Battery Saver and disabled system animations also use the static glow.

Bass pulses expand the contours, midrange energy changes their movement and high frequencies add smaller ripples. The waves retract on pause. Analysis runs only for a visible, active player. Standard mono and stereo 16-bit PCM playback drives the effect. Other output formats use gentle motion. Android's own media notification keeps its system appearance.

[View the original lock-screen concept](design/lock-player.png). The player draws three moving contours with a hardware-accelerated gradient and includes a Close button. The image is a design mockup.

## Files and privacy

- Only selected documents are opened. Playback and local artwork work offline. Online searches send the typed terms to the selected provider. Audio files are never uploaded.
- Searches can include incomplete listings. The preview links to the image source so you can check the terms of use.
- Editing briefly pauses playback. The app makes a private backup, stages the edit, and verifies the saved file against the staged copy. If interrupted, use **Restore original** before editing again. Keep independent backups of important tracks. Uninstalling or clearing app data deletes any pending recovery copy.
- Use untagged MP3s or standard ID3v2.3 and v2.4 files. Unsupported tag flags, malformed frames, and tags over 16 MiB are rejected. The writer preserves other frames and the original audio stream. Selected images are limited to 16 MiB and scaled down to at most 1200 pixels on the longest side. Some other players may cache older artwork.

## Build and test

Use JDK 17 and the Android SDK with platform 35. Open the project in Android Studio or set ANDROID_HOME and run:

```sh
./gradlew :app:assembleDebug
./tests/check.sh
```

The debug APK goes to `app/build/outputs/apk/debug/`. The standalone metadata and wave tests require a JDK, FFmpeg and ffprobe. They check audio-band separation, timing, waveform bounds and pause behavior with synthetic signals. The metadata tests use generated silence and solid-color images and compare the audio stream, front and back covers, and metadata before and after edits.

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
