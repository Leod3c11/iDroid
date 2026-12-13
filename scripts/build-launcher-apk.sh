#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds the standalone native Android Glass Home launcher APK (launcher/) into
# build/launcher/glass-launcher.apk using Android SDK command-line tools (no Gradle).
set -e
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
O=build/launcher
VERSION_NAME="${VERSION_NAME:-1.0.0}"
VERSION_CODE="${VERSION_CODE:-1}"

rm -rf "$O" && mkdir -p "$O/classes" "$O/dex" "$O/gen"
"$BT/aapt2" compile --dir launcher/res -o "$O/res.zip"
"$BT/aapt2" link -o "$O/base.apk" -I "$JAR" --manifest launcher/AndroidManifest.xml \
  --java "$O/gen" --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$O/res.zip"
javac --release 8 -Xlint:-options -cp "$JAR" -d "$O/classes" $(find launcher/src "$O/gen" -name '*.java')
"$BT/d8" --lib "$JAR" --min-api 26 --output "$O/dex" $(find "$O/classes" -name '*.class')
(cd "$O/dex" && zip -q -j ../base.apk classes.dex)
"$BT/zipalign" -f 4 "$O/base.apk" "$O/aligned.apk"

KS=build/launcher-debug.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
  -alias glasslauncher -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Glass Home" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$O/glass-launcher.apk" "$O/aligned.apk"
ls -lh "$O/glass-launcher.apk"
echo "build-launcher-apk.sh: built $O/glass-launcher.apk (version $VERSION_NAME)"
