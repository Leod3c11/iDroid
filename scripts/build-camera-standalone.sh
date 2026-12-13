#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Build the independent Camera package without Gradle or the iDroid runtime.
set -eu
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/dev/env/android-sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/android-36/android.jar"
[ -f "$JAR" ] || JAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
OUT=build/apk/camera-standalone
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
"$BT/aapt2" link --debug-mode -o "$OUT/base.apk" -I "$JAR" --manifest camera-standalone/AndroidManifest.xml --java "$OUT/gen" --version-code 1 --version-name 0.1
javac --release 8 -Xlint:-options -cp "$JAR" -d "$OUT/classes" $(find camera-standalone/src "$OUT/gen" -name "*.java")
"$BT/d8" --lib "$JAR" --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name "*.class")
(cd "$OUT/dex" && zip -q -j ../base.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
KEY=build/camera-standalone-debug.keystore; mkdir -p build
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias camera -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Standalone Camera" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android --out "$OUT/camera-standalone.apk" "$OUT/aligned.apk"
ls -lh "$OUT/camera-standalone.apk"
