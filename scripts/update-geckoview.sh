#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
gradle_file="$repo_root/app/build.gradle.kts"
metadata_url="https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview-arm64-v8a/maven-metadata.xml"

current="$(sed -n 's/^val geckoViewVersion = "\([^"]*\)".*/\1/p' "$gradle_file" | head -n1)"
if [[ -z "$current" ]]; then
    echo "ERROR: val geckoViewVersion not found in $gradle_file" >&2
    exit 1
fi

metadata="$(curl -fsSL --max-time 30 "$metadata_url")"
latest="$(printf '%s' "$metadata" | sed -n 's:.*<release>\([^<]*\)</release>.*:\1:p' | head -n1)"
if [[ -z "$latest" ]]; then
    latest="$(printf '%s' "$metadata" | sed -n 's:.*<latest>\([^<]*\)</latest>.*:\1:p' | head -n1)"
fi
if [[ -z "$latest" ]]; then
    echo "ERROR: latest version not found in maven-metadata.xml" >&2
    exit 1
fi

echo "Current GeckoView: $current"
echo "Latest GeckoView:  $latest"

if [[ "$latest" == "$current" ]]; then
    echo "Already up to date, no changes."
    exit 0
fi

matches="$(grep -c '^val geckoViewVersion = ' "$gradle_file")"
if [[ "$matches" -ne 1 ]]; then
    echo "ERROR: found $matches val geckoViewVersion lines, expected 1" >&2
    exit 1
fi

sed -i -E "s|^(val geckoViewVersion = \")[^\"]*(\".*)$|\1${latest}\2|" "$gradle_file"

git -C "$repo_root" diff -- app/build.gradle.kts
