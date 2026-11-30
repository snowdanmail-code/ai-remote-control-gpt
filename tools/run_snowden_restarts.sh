#!/usr/bin/env bash
set -euo pipefail

app=com.example.airemote.dev
entry="$app/com.example.airemote.MainActivity"

persisted_state() {
    adb exec-out run-as "$app" cat         shared_prefs/operator_control_v1.xml shared_prefs/snowden_training.xml
}

state="$(persisted_state)"
grep -q 'name="emergency_stopped" value="true"' <<< "$state"
grep -q 'name="hands" value="17"' <<< "$state"
grep -q 'name="chips" value="129"' <<< "$state"

for ((launch=1; launch<=100; launch++)); do
    adb shell am force-stop "$app"
    result="$(adb shell am start -W -n "$entry" | tr -d '\r')"
    grep -qx 'Status: ok' <<< "$result"
    grep -qx 'LaunchState: COLD' <<< "$result"
    test "$(persisted_state)" = "$state"
    echo "Launch $launch / 100, STOP and training data intact"
done
echo 'Verified cold launches: 100'
