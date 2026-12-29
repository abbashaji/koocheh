#!/bin/sh
# Runs the pinned Gradle from the repo root. No wrapper jar is committed.
# Usage: sh scripts/gradle.sh <args>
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

# Gradle 8.10.2 cannot run on the newest JDKs: prefer an installed JDK 17, then 21.
for JDK in "${JAVA_HOME_17_X64:-}" /usr/lib/jvm/*-17-* /usr/lib/jvm/*-17 \
    "${JAVA_HOME_21_X64:-}" /usr/lib/jvm/*-21-* /usr/lib/jvm/*-21; do
    if [ -n "$JDK" ] && [ -x "$JDK/bin/javac" ]; then
        JAVA_HOME=$JDK
        export JAVA_HOME
        break
    fi
done

cd "$ROOT"
exec "$DIST/bin/gradle" "$@"
