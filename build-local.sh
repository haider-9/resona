#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[[ $(uname -sm) == 'Linux x86_64' ]] || { echo 'This setup targets Linux x86-64.' >&2; exit 1; }
cache="${XDG_CACHE_HOME:-$HOME/.cache}/resona-build"
mkdir -p "$cache" release
tmp=$(mktemp -d "$cache/setup.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
fetch() {
    curl --proto '=https' --proto-redir '=https' -fL --retry 3 --connect-timeout 20 --progress-bar "$1" -o "$2"
}

# Gradle 8.11.1 cannot run on JDK 27. Keep the host Java selection unchanged.
jdk="$cache/jdk-17"
for candidate in "${JAVA_HOME:-}" /usr/lib/jvm/java-17-openjdk /usr/lib/jvm/java-17-openjdk-amd64 "$jdk"; do
    if [[ -x "$candidate/bin/javac" && -f "$candidate/release" ]] && grep -q '^JAVA_VERSION="17[."]' "$candidate/release"; then
        jdk="$candidate"
        break
    fi
done
if [[ ! -x "$jdk/bin/javac" ]]; then
    echo 'Downloading Amazon Corretto JDK 17'
    name=amazon-corretto-17-x64-linux-jdk.tar.gz
    fetch "https://corretto.aws/downloads/latest_sha256/$name" "$tmp/checksum"
    fetch "https://corretto.aws/downloads/latest/$name" "$tmp/java.tar.gz"
    checksum=$(awk 'NR==1 {print $1}' "$tmp/checksum")
    [[ "$checksum" =~ ^[0-9A-Fa-f]{64}$ ]] || { echo 'Missing JDK checksum.' >&2; exit 1; }
    printf '%s  %s\n' "$checksum" "$tmp/java.tar.gz" | sha256sum --check -
    mkdir "$tmp/jdk"
    tar -xzf "$tmp/java.tar.gz" --strip-components=1 -C "$tmp/jdk"
    mv "$tmp/jdk" "$jdk"
fi
export JAVA_HOME="$jdk" PATH="$jdk/bin:$PATH"
java -version

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$cache/sdk}}"
if [[ -f local.properties ]]; then
    configured=$(sed -n 's/^sdk.dir=//p' local.properties | head -1)
    sdk="${configured:-$sdk}"
fi
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
tools="$sdk/build-tools/35.0.0"
if [[ ! -f "$sdk/platforms/android-35/android.jar" || ! -x "$tools/apksigner" || ! -x "$tools/aapt2" ]]; then
    manager="$cache/cmdline-tools/bin/sdkmanager"
    if [[ -x "$sdk/cmdline-tools/latest/bin/sdkmanager" ]]; then
        manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
    elif [[ ! -x "$manager" ]]; then
        echo 'Downloading Android SDK command-line tools'
        fetch https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip "$tmp/tools.zip"
        # Google SDK repository checksum for cmdline-tools 19.0, Linux.
        printf '5fdcc763663eefb86a5b8879697aa6088b041e70  %s\n' "$tmp/tools.zip" | sha1sum --check -
        unzip -q "$tmp/tools.zip" -d "$tmp"
        mv "$tmp/cmdline-tools" "$cache/cmdline-tools"
    fi
    mkdir -p "$sdk"
    echo 'Installing Android SDK 35. Review any license prompt in this terminal.'
    "$manager" --sdk_root="$sdk" "platforms;android-35" "build-tools;35.0.0" "platform-tools"
fi
[[ -f "$sdk/platforms/android-35/android.jar" && -x "$tools/apksigner" ]] || {
    echo 'SDK setup incomplete. Check the download and license prompts above.' >&2; exit 1;
}
echo 'Building the Resona release locally'
./gradlew --console=plain --max-workers=4 :app:assembleRelease
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
[[ -s "$unsigned" ]] || { echo 'Missing release APK.' >&2; exit 1; }
version=$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts)
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
apk="Resona-$version.apk"

# Reuse the release identity used by publish.sh.
keys="${XDG_DATA_HOME:-$HOME/.local/share}/resona-signing"
umask 077
mkdir -p "$keys"
if [[ ! -e "$keys/resona.p12" && ! -e "$keys/password" ]]; then
    openssl rand -hex 32 > "$keys/password"
    keytool -genkeypair -alias resona -keyalg RSA -keysize 3072 -validity 10000 \
        -storetype PKCS12 -keystore "$keys/resona.p12" -storepass:file "$keys/password" -dname "CN=Resona"
    echo "Back up both signing files securely in $keys"
fi
"$tools/apksigner" sign --ks "$keys/resona.p12" --ks-key-alias resona \
    --ks-pass "file:$keys/password" --v4-signing-enabled false --out "$tmp/$apk" "$unsigned"
"$tools/apksigner" verify --verbose "$tmp/$apk"
mv "$tmp/$apk" "release/$apk"
(cd release && sha256sum "$apk" > "$apk.sha256")
echo "Signed and verified APK: $PWD/release/$apk"
