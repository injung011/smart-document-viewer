#!/usr/bin/env bash
# Runs inside the Android emulator job: installs the app + tests, runs them,
# then prints the screenshots into the log (base64) so they can be reviewed.
set -u
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant com.injung.smartviewer android.permission.POST_NOTIFICATIONS || true
adb shell am instrument -w -r com.injung.smartviewer.test/androidx.test.runner.AndroidJUnitRunner | tee instrument.txt
mkdir -p shots
adb pull /sdcard/Android/data/com.injung.smartviewer/files/shots/. shots/ || true
for f in shots/*.jpg; do
  [ -f "$f" ] || continue
  echo "SHOT-BEGIN $(basename "$f")"
  base64 -w0 "$f"; echo
  echo "SHOT-END"
done
adb logcat -d -s ScreenshotTest:I | tail -5 || true
grep -q "^OK (" instrument.txt || { echo "Instrumentation tests failed"; exit 1; }
