#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
repo=haider-9/resona
version=0.1.1
tag="v$version"
if [[ -f release/history/HEAD && ! -f .git/HEAD ]]; then
    export GIT_DIR="$PWD/release/history" GIT_WORK_TREE="$PWD"
fi
for tool in git gh java keytool openssl curl sha256sum; do command -v "$tool" >/dev/null; done
[[ "$(git branch --show-current)" == main && -z "$(git status --porcelain)" ]] || {
    echo 'Run from a clean, committed main branch.' >&2; exit 1;
}
if ! git remote get-url origin >/dev/null 2>&1; then
    git remote add origin "https://github.com/$repo.git"
fi
case "$(git remote get-url --push origin)" in
    "https://github.com/$repo.git"|"https://github.com/$repo"|"git@github.com:$repo.git") ;;
    *) echo 'Check the origin URL before publishing.' >&2; exit 1 ;;
esac
commit=$(git rev-parse HEAD)
if git rev-parse --verify "refs/tags/$tag" >/dev/null 2>&1; then
    [[ "$(git rev-parse "$tag^{commit}")" == "$commit" ]] || { echo 'Tag points to another commit.'; exit 1; }
fi
git push -u origin main
# Select only the main-branch push build for exactly the local commit.
run=""
for attempt in {1..24}; do
    run=$(gh run list -R "$repo" --branch main --event push --commit "$commit" \
        --json databaseId,workflowName --jq '[.[] | select(.workflowName == "Android")][0].databaseId // empty')
    [[ -n "$run" ]] && break
    sleep 5
done
[[ -n "$run" ]] || { echo "No Android build found. Check Actions on GitHub."; exit 1; }
gh run watch "$run" -R "$repo" --exit-status
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
gh run download "$run" -R "$repo" --name resona-unsigned --dir "$tmp"
jar=$(find "$HOME/.gradle/caches/modules-2/files-2.1/com.android.tools.build/apksig/8.5.2" \
    -name 'apksig-8.5.2.jar' -print -quit 2>/dev/null || true)
if [[ -z "$jar" ]]; then
    jar="$tmp/apksig.jar"
    curl -fsSL https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.5.2/apksig-8.5.2.jar -o "$jar"
fi
echo "c4f6fdf2148490296f422a7eb37647ea11d1c3b02f1f2349c33ce257f3c29b1f  $jar" | sha256sum --check -
keys="${XDG_DATA_HOME:-$HOME/.local/share}/resona-signing"
umask 077
mkdir -p "$keys" release
if [[ ! -e "$keys/resona.p12" && ! -e "$keys/password" ]]; then
    openssl rand -hex 32 > "$keys/password"
    keytool -genkeypair -alias resona -keyalg RSA -keysize 3072 -validity 10000 \
        -storetype PKCS12 -keystore "$keys/resona.p12" -storepass:file "$keys/password" -dname "CN=Resona"
    echo "Back up the private signing directory securely: $keys"
fi
apk="Resona-$version.apk"
RESONA_PASSWORD="$(cat "$keys/password")" java -cp "$jar" scripts/Sign.java \
    "$keys/resona.p12" "$tmp/app-release-unsigned.apk" "release/$apk"
(cd release && sha256sum "$apk" > "$apk.sha256")
git rev-parse --verify "refs/tags/$tag" >/dev/null 2>&1 || git tag -a "$tag" -m "Resona $version"
git push origin "refs/tags/$tag"
gh release create "$tag" -R "$repo" --verify-tag --title "Resona $version" \
    --notes-file "notes/$tag.md" "release/$apk" "release/$apk.sha256"
