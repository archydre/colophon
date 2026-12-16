#!/usr/bin/env bash
# Runs the conversion engine on a connected Android device's runtime (ART), outside the app.
#
# Android's regex engine (ICU) and class library differ from the JVM's, so code that passes
# `./gradlew test` can still fail on a phone. This dexes the engine, runs it with app_process,
# initializes every class in `core`, and converts each ebook given (all output formats).
#
#   scripts/android-check/run.sh book.epub other.azw3 old.mobi
#
# Needs: adb with one device attached, JDK 17, and Android build-tools (d8) in $ANDROID_HOME.
set -euo pipefail
cd "$(dirname "$0")/../.."
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
D8="$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)d8"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
REMOTE=/data/local/tmp/colophon-check

./gradlew -q :cli:installDist
LIB=cli/build/install/colophon/lib
CP=$(ls "$LIB"/{core,kotlin-stdlib,jsoup,kotlinx-serialization-core-jvm,kotlinx-serialization-json-jvm}*.jar | paste -sd:)

javac -d "$WORK/classes" -cp "$CP" scripts/android-check/OnDevice.java
jar cf "$WORK/harness.jar" -C "$WORK/classes" .
"$D8" --min-api 26 --output "$WORK" "$WORK/harness.jar" ${CP//:/ } 2> >(grep -v '^Warning' >&2)
unzip -Z1 "$LIB/core.jar" | grep '\.class$' | sed 's/\.class$//; s|/|.|g' > "$WORK/classes.txt"
# The engine reads its CSS, fonts and hyphenation patterns as Java resources: ship them next to the dex.
mkdir "$WORK/pkg" && (cd "$WORK/pkg" && unzip -q "$OLDPWD/$LIB/core.jar" -x '*.class' 'META-INF/*' && cp "$WORK/classes.dex" .)
jar cf "$WORK/check.jar" -C "$WORK/pkg" .

adb shell rm -rf "$REMOTE" && adb shell mkdir -p "$REMOTE/in"
adb push -q "$WORK/check.jar" "$WORK/classes.txt" "$REMOTE/"
args=()
for f in "$@"; do adb push -q "$f" "$REMOTE/in/"; args+=("in/$(basename "$f")"); done
adb shell "cd $REMOTE && CLASSPATH=$REMOTE/check.jar app_process -Xmx512m / OnDevice classes.txt ${args[*]}"
adb shell rm -rf "$REMOTE"
