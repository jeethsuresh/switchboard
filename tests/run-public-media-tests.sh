#!/bin/bash
# Explicit opt-in: public services may change or reject datacenter traffic.
set -euo pipefail
task_root="$(cd "$(dirname "$0")/.." && pwd)"
task_adb="${ADB:-adb}"
if [ "$("$task_adb" shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]; then
    echo 'This setup script is restricted to the isolated emulator.' >&2
    exit 1
fi
mkdir -p "$task_root/device-results"
"$task_adb" install -r -t "$task_root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
task_failed=0
for task_case in youtube-vod youtube-live twitch-live twitch-vod; do
    task_extra=()
    case "$task_case" in
        youtube-vod) task_url='https://www.youtube.com/watch?v=094y1Z2wpJg'; task_extra=(-e noRebuffer true -e sponsorAt 1248 -e sponsorEnd 1328.521);;
        youtube-live) task_url='https://www.youtube.com/@LofiGirl/live';;
        twitch-live) task_url='https://www.twitch.tv/lofigirl';;
        twitch-vod) task_url='https://www.twitch.tv/videos/2920156347';;
    esac
    task_meta="$task_root/device-results/$task_case-metadata.log"
    "$task_adb" shell am instrument -w -e allowExternal true -e mode native-metadata -e url "$task_url" ca.jeeth.switchboard.test/ca.jeeth.switchboard.LivePlaybackProbe | tee "$task_meta"
    if grep -q 'INSTRUMENTATION_RESULT: failure=' "$task_meta" || ! grep -q 'INSTRUMENTATION_CODE: -1' "$task_meta"; then task_failed=1; fi
    task_log="$task_root/device-results/$task_case.log"
    "$task_adb" shell am instrument -w -e allowExternal true -e requireNative true -e observeMs 15000 -e url "$task_url" "${task_extra[@]}" ca.jeeth.switchboard.test/ca.jeeth.switchboard.LivePlaybackProbe | tee "$task_log"
    if grep -q 'INSTRUMENTATION_RESULT: failure=' "$task_log" || ! grep -q 'INSTRUMENTATION_CODE: -1' "$task_log"; then
        task_failed=1
    fi
done
exit "$task_failed"
