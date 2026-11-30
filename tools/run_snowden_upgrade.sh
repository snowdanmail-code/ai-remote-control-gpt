#!/usr/bin/env bash
set -euo pipefail

old_apk="$1"
new_apk="$2"
app=com.example.airemote.dev
main="$app/com.example.airemote.MainActivity"
tools="$ANDROID_HOME/build-tools/35.0.0"

printf '%s  %s\n' '57de1b121a2c788ad93c50a8a489f5b177a2a38da58614a0562efe16fbb24429' "$old_apk" | sha256sum -c
for apk in "$old_apk" "$new_apk"; do
    "$tools/apksigner" verify --print-certs "$apk" |
        grep -F 'certificate SHA-256 digest: 511567f44b5e527b8b388d0ea2a66ad30725a856ef76670c027b88c25007cd2c'
    "$tools/aapt" dump badging "$apk" | grep -F "package: name='$app'" > /dev/null
done

adb install "$old_apk"
old_launch="$(adb shell am start -W -n "$main" | tr -d '\r')"
grep -qx 'Status: ok' <<< "$old_launch"
adb shell dumpsys package "$app" | grep -F 'versionCode=103' > /dev/null
adb shell am force-stop "$app"
adb shell run-as "$app" mkdir -p shared_prefs

printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><boolean name="emergency_stopped" value="true" /></map>' |
    adb shell -T "run-as $app sh -c 'cat > shared_prefs/operator_control_v1.xml'"
printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><float name="x_fraction" value="0.42" /><float name="y_fraction" value="0.31" /></map>' |
    adb shell -T "run-as $app sh -c 'cat > shared_prefs/operator_stop_overlay.xml'"

preferences() {
    adb exec-out run-as "$app" cat         shared_prefs/operator_control_v1.xml shared_prefs/operator_stop_overlay.xml
}
before="$(preferences)"
grep -q 'name="emergency_stopped" value="true"' <<< "$before"
grep -q 'name="x_fraction" value="0.42"' <<< "$before"
grep -q 'name="y_fraction" value="0.31"' <<< "$before"

adb install -r "$new_apk"
new_launch="$(adb shell am start -W -n "$main" | tr -d '\r')"
grep -qx 'Status: ok' <<< "$new_launch"
adb shell dumpsys package "$app" | grep -F 'versionCode=104' > /dev/null
test "$(preferences)" = "$before"
sha256sum "$new_apk"
echo 'Verified in-place upgrade 103 -> 104, STOP and saved overlay position intact'
