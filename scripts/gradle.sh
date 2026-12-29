#!/bin/sh
# Runs the pinned Gradle from the repo root. No wrapper jar is committed.
set -eu

VERSION=8.10.2
URL="https://services.gradle.org/distributions/gradle-$VERSION-bin.zip"
ROOT=$(cd "$(dirname "$0")/.." && pwd)
CACHE="$HOME/.cache/koocheh-gradle"
DIST="$CACHE/gradle-$VERSION"

if [ ! -x "$DIST/bin/gradle" ]; then
    mkdir -p "$CACHE"
    TMP=$(mktemp -d "$CACHE/tmp.XXXXXX")
    trap 'rm -rf "$TMP"' EXIT
    curl -fsSL --retry 3 -o "$TMP/gradle.zip" "$URL"
    SUM=$(curl -fsSL --retry 3 "$URL.sha256")
    echo "$SUM  $TMP/gradle.zip" | sha256sum -c - >/dev/null
    unzip -q "$TMP/gradle.zip" -d "$TMP"
    rm -rf "$DIST"
    mv "$TMP/gradle-$VERSION" "$DIST"
    rm -rf "$TMP"
    trap - EXIT
fi

cd "$ROOT"
exec "$DIST/bin/gradle" "$@"
