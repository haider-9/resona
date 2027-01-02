#!/usr/bin/env bash
# Run offline after Gradle has resolved the project and Android lint tooling once.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=app/src/main/java/dev/haider/resona
base=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/.cache/resona-build/sdk}}
android=$sdk/platforms/android-35/android.jar
compiler=$(printf '%s:' "$base"/org.jetbrains.kotlin/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime,kotlin-daemon-embeddable}/2.1.20/*/*.jar "$base"/org.jetbrains.kotlin/kotlin-reflect/*/*/*.jar "$base"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.1/*/*.jar "$base"/org.jetbrains.intellij.deps/trove4j/*/*/*.jar "$base"/org.jetbrains/annotations/*/*/*.jar)
unzip -p "$base"/androidx.activity/activity/1.10.1/*/*.aar classes.jar > "$tmp/activity.jar"
deps=$(printf '%s:' "$base"/org.jetbrains.kotlin/kotlin-stdlib/2.1.20/*/*.jar "$base"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.1/*/*.jar "$base"/org.json/json/*/*/*.jar "$tmp/activity.jar")
javac --release 17 -d "$tmp" "$src/CoverTag.java"
java -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
    -classpath "$tmp:$deps$android" -d "$tmp" "$src"/{LibraryIndex,LibraryView,ReleaseFeed,MusicPicker,ArtworkApi,LyricsData,EditTransaction}.kt tests/Regression.kt
javac --release 17 -cp "$tmp:$deps" -d "$tmp" tests/picker/android/*/*.java tests/picker/PickerCheck.java
java -ea -cp "$tmp:$deps" PickerCheck
ffmpeg -loglevel error -f lavfi -i anullsrc -t 1 -metadata title=Test -id3v2_version 4 "$tmp/input.mp3"
ffmpeg -loglevel error -f lavfi -i color=c=blue:s=180x180 -frames:v 1 "$tmp/cover.jpg"
for spec in m4a:aac aac:aac flac:flac wav:pcm_s16le ogg:libvorbis opus:libopus webm:libopus mka:flac; do
    file="$tmp/input.${spec%:*}"
    ffmpeg -loglevel error -f lavfi -i anullsrc -t 0.25 -c:a "${spec#*:}" "$file"
    ffmpeg -loglevel error -i "$file" -map 0:a:0 -f null -
done
java -ea -cp "$tmp:$deps" dev.haider.resona.RegressionKt "$tmp"
