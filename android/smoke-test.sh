#!/usr/bin/env bash
# UI smoke test on the connected phone (USB or wireless adb), against your real
# calendars and settings. Read-only. Unlike `./gradlew connectedAndroidTest`,
# this keeps the app (and its settings) installed afterwards.
#
#   android/smoke-test.sh     (several devices connected? set ANDROID_SERIAL)
set -euo pipefail
cd "$(dirname "$0")"

./gradlew -q :app:installRelease :app:installReleaseAndroidTest
out=$(adb shell am instrument -w io.github.lturcsanyi.gtodo.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r')
echo "$out"
# `am instrument` exits 0 even when tests fail; JUnit's summary line tells.
grep -q '^OK (' <<<"$out"
