#!/bin/bash
set -euo pipefail
task_root="$(cd "$(dirname "$0")/.." && pwd)"
task_adb="${ADB:-adb}"
"$task_adb" install -r "$task_root/app/build/outputs/apk/debug/app-debug.apk"
"$task_adb" install -r "$task_root/sender-android/build/outputs/apk/debug/sender-android-debug.apk"
"$task_adb" install -r -t "$task_root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
"$task_adb" install -r -t "$task_root/sender-android/build/outputs/apk/androidTest/debug/sender-android-debug-androidTest.apk"
"$task_adb" shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
"$task_adb" shell settings put global window_animation_scale 0
"$task_adb" shell settings put global transition_animation_scale 0
"$task_adb" shell settings put global animator_duration_scale 0
"$task_adb" shell input keyevent 82
"$task_adb" shell cmd overlay lookup android android:integer/config_navBarInteractionMode
for task_runner in ca.jeeth.switchboard.test/ca.jeeth.switchboard.StreamingProbe ca.jeeth.switchboard.sender.test/ca.jeeth.switchboard.sender.SenderProbe; do
    task_log="$(mktemp)"
    "$task_adb" shell am instrument -w "$task_runner" | tee "$task_log"
    if grep -q 'INSTRUMENTATION_RESULT: failure=' "$task_log" || ! grep -q 'INSTRUMENTATION_CODE: -1' "$task_log"; then
        rm -f "$task_log"
        exit 1
    fi
    rm -f "$task_log"
done

mkdir -p "$task_root/device-results"
for task_image in playlist-drawer.png saved-playlists.png; do
    "$task_adb" exec-out run-as ca.jeeth.switchboard cat "files/$task_image" > "$task_root/device-results/$task_image"
done
if [ "${SWITCHBOARD_PUBLIC_MEDIA:-false}" = true ]; then
    "$task_root/gradlew" -p "$task_root" :app:assembleDebugAndroidTest -PprobeRunner=ca.jeeth.switchboard.LivePlaybackProbe --no-daemon
    bash "$task_root/tests/run-public-media-tests.sh"
fi
