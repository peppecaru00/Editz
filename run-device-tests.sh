#!/bin/sh
# Usage: run-device-tests.sh <adb serial> [class]. Installs both APKs on that device only and runs the instrumented tests.
set -e
cd "$(dirname "$0")"
adb="${ADB:-adb}" # set ADB when an outdated adb comes first on the PATH
"$adb" -s "$1" install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
"$adb" -s "$1" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
"$adb" -s "$1" shell am instrument -w ${2:+-e class $2} app.editz.test/androidx.test.runner.AndroidJUnitRunner
