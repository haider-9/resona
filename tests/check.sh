#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=app/src/main/java/dev/haider/resona
javac --release 17 -d "$tmp" "$src"/{CoverTag,OrganicAudio,WaveMotion}.java tests/{TagCheck,FrameCheck,WaveCheck}.java
java -cp "$tmp" WaveCheck
cd "$tmp"
ffmpeg -loglevel error -f lavfi -i color=c=blue:s=160x160 -frames:v 1 blue.jpg
ffmpeg -loglevel error -f lavfi -i color=c=red:s=320x320 -frames:v 1 red.jpg
for v in 0 3 4; do
    ffmpeg -loglevel error -f lavfi -i anullsrc -t 1 -metadata title='A sample' -metadata artist='Test' -id3v2_version "$v" input.mp3 -y
    java -cp . TagCheck input.mp3 first.mp3 blue.jpg
    java -cp . TagCheck first.mp3 second.mp3 red.jpg
    ffmpeg -loglevel error -i second.mp3 -map 0:v:0 -c copy -frames:v 1 extracted.jpg -y
    cmp red.jpg extracted.jpg
    test "$(ffprobe -v error -select_streams v -show_entries stream=index -of csv=p=0 second.mp3 | wc -l)" -eq 1
    for file in input second; do
        ffmpeg -loglevel error -i "$file.mp3" -map 0:a -c copy -f hash - > "$file.hash"
        ffprobe -v error -show_entries format_tags=artist,title -of csv=p=0 "$file.mp3" > "$file.tags"
    done
    cmp input.hash second.hash
    cmp input.tags second.tags
    java -cp . FrameCheck
    echo "Passed ID3 version $v"
done
printf 'ID3\004\000\000\177\177\177\177' > bad.mp3
java -cp . TagCheck bad.mp3 tmp.mp3 blue.jpg reject
java -cp . TagCheck blue.jpg tmp.mp3 red.jpg reject
java -cp . TagCheck input.mp3 tmp.mp3 input.mp3 reject
echo "Passed malformed input tests"
