#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later

# Builds the app installer's daemon (guest/installer, arm64e, iOS SDK) into
# build/guest-installer/idroid-installd, ad hoc signed with its entitlements. The app puts it
# into the root's /usr/libexec at every boot (GuestFiles); scripts/install-installer.sh does
# from a computer.
set -e
cd "$(dirname "$0")/.."
O=build/guest-installer
mkdir -p "$O"
xcrun -sdk iphoneos clang -arch arm64e -miphoneos-version-min=27.0 -O1 -g -Wall -fobjc-arc \
  -framework Foundation guest/installer/idroid-installd.m -o "$O/idroid-installd"
rm -rf "$O/idroid-installd.dSYM"
codesign -f -s - --entitlements guest/installer/entitlements.plist "$O/idroid-installd" 2>/dev/null
ls -l "$O/idroid-installd"

# A foreground UIKit client for user-initiated text transfers. Install only on request.
app="$O/clip/Payload/Clip.app"
mkdir -p "$app"
cp guest/clipboard/Info.plist "$app/"
xcrun -sdk iphoneos clang -arch arm64 -miphoneos-version-min=15.0 -O1 -Wall -fobjc-arc \
  -framework Foundation -framework UIKit guest/clipboard/main.m -o "$app/Clip"
codesign -f -s - "$app"

# Minimal UIKit stub reused for Android app shortcuts on the iOS Home Screen.
# Left unsigned with header padding so idroid-installd ad-hoc signs each bundle with its own ID.
mkdir -p "$O/androidbridge"
xcrun -sdk iphoneos clang -arch arm64 -miphoneos-version-min=15.0 -O1 -Wall -fobjc-arc \
  -Wl,-no_adhoc_codesign -Wl,-headerpad,0x40 \
  -framework Foundation -framework UIKit -framework QuartzCore guest/androidbridge/main.m -o "$O/androidbridge/AndroidBridge"
codesign --remove-signature "$O/androidbridge/AndroidBridge" 2>/dev/null || true
ls -l "$O/androidbridge/AndroidBridge"
