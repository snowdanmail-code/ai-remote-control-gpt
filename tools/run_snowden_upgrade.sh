#!/usr/bin/env bash
set -euo pipefail

old_apk="$1"
new_apk="$2"
old_version="${3:-112}"
new_version="${4:-113}"
checksum_file="${5:-}"
[[ "$old_version" =~ ^[0-9]+$ && "$new_version" =~ ^[0-9]+$ ]]
(( new_version > old_version ))
app=com.example.airemote.dev
main="$app/com.example.airemote.MainActivity"
tools="$ANDROID_HOME/build-tools/35.0.0"

# A new baseline comes from the pinned, previously successful Actions run.
# Check its published SHA-256 before installation; preserve the old pinned
# checksum for legacy callers. The certificate/package check below is unchanged.
if [[ -n "$checksum_file" ]]; then
    read -r expected_hash expected_name < "$checksum_file"
    [[ "$expected_hash" =~ ^[0-9a-f]{64}$ ]]
    [[ "$expected_name" == "$(basename "$old_apk")" ]]
else
    [[ "$old_version" == 112 && "$new_version" == 113 ]]
    expected_hash='df9ebf112f49e0909d5393a003e4d2d63e1efb1652aaf903ff253ac221c2aa28'
fi
printf '%s  %s\n' "$expected_hash" "$old_apk" | sha256sum -c
for apk in "$old_apk" "$new_apk"; do
    "$tools/apksigner" verify --print-certs "$apk" |
        grep -F 'certificate SHA-256 digest: 511567f44b5e527b8b388d0ea2a66ad30725a856ef76670c027b88c25007cd2c'
    "$tools/aapt" dump badging "$apk" | grep -F "package: name='$app'" > /dev/null
done

adb install "$old_apk"
old_launch="$(adb shell am start -W -n "$main" | tr -d '\r')"
grep -qx 'Status: ok' <<< "$old_launch"
adb shell dumpsys package "$app" | grep -E "versionCode=${old_version}([[:space:]]|$)" > /dev/null
adb shell am force-stop "$app"
adb shell run-as "$app" mkdir -p shared_prefs

printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><boolean name="emergency_stopped" value="true" /></map>' |
    adb shell -T "run-as $app sh -c 'cat > shared_prefs/operator_control_v1.xml'"
printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><float name="x_fraction" value="0.42" /><float name="y_fraction" value="0.31" /></map>' |
    adb shell -T "run-as $app sh -c 'cat > shared_prefs/operator_stop_overlay.xml'"

printf '%s\n' '<?xml version="1.0" encoding="utf-8"?><map><long name="hands" value="17" /><long name="chips" value="129" /></map>' |
    adb shell -T "run-as $app sh -c 'cat > shared_prefs/snowden_training.xml'"

fixture_dir="$(mktemp -d)"
trap 'rm -rf "$fixture_dir"' EXIT
python3 - "$fixture_dir/before.db" <<'PYCODE'
import re
import sqlite3
import sys
from pathlib import Path

store = Path("android/app/src/main/java/com/example/airemote/AndroidHandLearningStore.kt")
schema = re.findall(r'db\.execSQL\("""(CREATE TABLE.*?)"""\)', store.read_text(), re.S)
assert len(schema) == 4
with sqlite3.connect(sys.argv[1]) as db:
    for sql in schema:
        db.execute(sql)
    db.execute("PRAGMA user_version=1")
    db.execute("INSERT INTO completed_hands VALUES(?,?,?,?,?)", ("upgrade_table", "upgrade_hand", 1, 12, 30))
    db.execute("INSERT INTO hand_hero_actions VALUES(?,?,?,?,?,?,?)",
        ("upgrade_table", "upgrade_hand", "action1", "RIVER", "CALL", 4, 10))
    db.execute("INSERT INTO opponents(opponent_key, observed_hands) VALUES(?,?)", ("upgrade_opponent", 1))
PYCODE
adb shell run-as "$app" mkdir -p databases
adb shell -T "run-as $app sh -c 'cat > databases/hand_learning_v1.db'" < "$fixture_dir/before.db"

preferences() {
    adb exec-out run-as "$app" cat         shared_prefs/operator_control_v1.xml shared_prefs/operator_stop_overlay.xml shared_prefs/snowden_training.xml
}
before="$(preferences)"
grep -q 'name="emergency_stopped" value="true"' <<< "$before"
grep -q 'name="x_fraction" value="0.42"' <<< "$before"
grep -q 'name="y_fraction" value="0.31"' <<< "$before"

adb install -r "$new_apk"
new_launch="$(adb shell am start -W -n "$main" | tr -d '\r')"
grep -qx 'Status: ok' <<< "$new_launch"
adb shell dumpsys package "$app" | grep -E "versionCode=${new_version}([[:space:]]|$)" > /dev/null
test "$(preferences)" = "$before"
adb shell am force-stop "$app"
adb exec-out run-as "$app" cat databases/hand_learning_v1.db > "$fixture_dir/after.db"
python3 - "$fixture_dir/after.db" <<'PYCODE'
import sqlite3
import sys

with sqlite3.connect(sys.argv[1]) as db:
    assert db.execute("PRAGMA integrity_check").fetchone() == ("ok",)
    assert db.execute("SELECT * FROM completed_hands").fetchall() == [("upgrade_table", "upgrade_hand", 1, 12, 30.0)]
    assert db.execute("SELECT action FROM hand_hero_actions").fetchall() == [("CALL",)]
    assert db.execute("SELECT observed_hands FROM opponents").fetchall() == [(1,)]
    print("Retained SQLite rows; schema version", db.execute("PRAGMA user_version").fetchone()[0])
PYCODE
sha256sum "$new_apk"
echo "Verified in-place upgrade $old_version -> $new_version, STOP, overlay position, training preferences and SQLite rows intact"
