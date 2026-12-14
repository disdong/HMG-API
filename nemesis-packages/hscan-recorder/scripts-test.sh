#!/bin/sh
# The package's scripts against a fake head unit: fake pm/service/getprop/setprop/app_process
# (they log what they're asked), a fake USB stick (HSR_MOUNTS) and a fake NEMESIS stage.
# Runs with sh, or the shell in HSR_SH (CI: mksh too, the head unit's shell).
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SH=${HSR_SH:-sh}
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fails=0
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: got [$3], want [$2]"; fails=$((fails + 1)); fi; }

B=$T/bin; mkdir -p "$B"
cat > "$B/pm" <<'X'
#!/bin/sh
echo "pm $*" >> "$FAKE/calls"
case $1 in
    path) [ -f "$FAKE/app-installed" ] && echo "package:/data/app/kr.hscan.recorder-1.apk"; exit 0 ;;
    uninstall) rm -f "$FAKE/app-installed"; echo Success ;;
    install) echo "boot_completed=$(cat "$FAKE/boot")" >> "$FAKE/calls"; : > "$FAKE/app-installed"; echo Success ;;
esac
X
cat > "$B/service" <<'X'
#!/bin/sh
echo "Service package: found"
X
cat > "$B/getprop" <<'X'
#!/bin/sh
cat "$FAKE/boot"
X
cat > "$B/setprop" <<'X'
#!/bin/sh
echo "$2" > "$FAKE/boot"
X
cat > "$B/app_process" <<'X'
#!/bin/sh
echo "app_process CLASSPATH=$CLASSPATH $*" >> "$FAKE/calls"
X
# the nemesis command that runs an uninstall: preun/postun look at their parent's command line
cat > "$B/nemesis-uninstall" <<'X'
#!/bin/sh
sh "$@"
exit $?
X
cat > "$B/nemesis-install" <<'X'
#!/bin/sh
sh "$@"
exit $?
X
chmod +x "$B"/*
export FAKE=$T/fake HSR_TEST_PATH=$B HSR_STATE=$T/state HSR_STAGE=$T/stage HSR_TMP=$T/tmp HSR_HMGAPI_MODS=$T/hmgapi-mods
mkdir -p "$FAKE" "$T/tmp" "$T/hmgapi-mods"
reset() { rm -rf "$FAKE" "$HSR_STATE" "$HSR_STAGE"; mkdir -p "$FAKE"; echo 1 > "$FAKE/boot"; : > "$FAKE/calls"; }
calls() { grep -c "$1" "$FAKE/calls" || true; }
P=$T/pkg; mkdir -p "$P/app"; cp -r "$HERE/scripts" "$HERE/svc" "$P/"; echo apk > "$P/app/HscanRecorder.apk"
run() { (cd "$P" && "$B/$1" "$2" >> "$T/out" 2>&1); }   # nemesis-install|nemesis-uninstall <script>

# preinstall: a new install puts the app in from /data/local/tmp with boot_completed 0 for the call
reset; run nemesis-install scripts/pre.sh
check "pre: installs the app" 1 "$(calls 'pm install')"
check "pre: boot_completed 0 for the call" 1 "$(calls 'boot_completed=0')"
check "pre: boot_completed back to 1" 1 "$(cat "$FAKE/boot")"
check "pre: nothing to remove on a first install" 0 "$(calls 'pm uninstall')"
check "pre: temp copy gone" "" "$(ls "$T/tmp")"
# an app already there (older build, other key): removed first
reset; : > "$FAKE/app-installed"; run nemesis-install scripts/pre.sh
check "pre: an installed app is removed first" 1 "$(calls 'pm uninstall kr.hscan.recorder')"
# the old HMG-API mod with the same app: refused
reset; mkdir -p "$T/hmgapi-mods/hscan-recorder"; echo '{}' > "$T/hmgapi-mods/hscan-recorder/mod.json"
r=0; run nemesis-install scripts/pre.sh || r=$?
check "pre: refuses while the HMG-API mod is there" 1 "$r"
check "pre: ... and touches nothing" 0 "$(calls pm)"
rm -rf "$T/hmgapi-mods/hscan-recorder"

# postinstall: the folder, private
reset; run nemesis-install scripts/post.sh
check "post: state folder made" yes "$([ -d "$HSR_STATE/out" ] && echo yes)"

# uninstall with a stick in: the finished files go to it, are checked, and leave the head unit
mk() { mkdir -p "$HSR_STATE/out"; echo "t,v" > "$HSR_STATE/out/rec-1.csv"; echo "m" > "$HSR_STATE/out/methods-1.txt"; echo "x" > "$HSR_STATE/out/rec-2.csv.part"; echo log > "$HSR_STATE/daemon.log"; echo "interval_ms=1000" > "$HSR_STATE/config"; }
U=$T/mnt/media_rw/usb0; mkdir -p "$U"
printf '/dev/block/vold/8:1 %s vfat rw,nosuid 0 0\n/dev/root /system ext4 ro 0 0\n' "$U" > "$T/mounts"
export HSR_MOUNTS=$T/mounts
reset; mk; : > "$FAKE/app-installed"; run nemesis-uninstall scripts/preun.sh
check "preun: files copied to the stick" "methods-1.txt rec-1.csv" "$(cd "$U/HscanRecorder" && echo methods-1.txt rec-1.csv | while read -r a b; do [ -f "$a" ] && [ -f "$b" ] && echo "$a $b"; done)"
check "preun: same bytes" "t,v" "$(cat "$U/HscanRecorder/rec-1.csv")"
check "preun: the service log too" log "$(cat "$U/HscanRecorder/daemon.log")"
check "preun: copied files gone from the head unit" "rec-2.csv.part" "$(ls "$HSR_STATE/out")"
run nemesis-uninstall scripts/postun.sh
check "postun: a file being written stays" "rec-2.csv.part" "$(ls "$HSR_STATE/out")"
check "postun: settings and log gone" "out" "$(ls "$HSR_STATE")"
check "postun: app removed if NEMESIS left it" 1 "$(calls 'pm uninstall')"
rm -rf "$U/HscanRecorder"
# nothing left: the whole folder goes
reset; mkdir -p "$HSR_STATE/out"; echo x > "$HSR_STATE/config"; run nemesis-uninstall scripts/postun.sh
check "postun: everything gone when nothing is waiting" no "$([ -e "$HSR_STATE" ] && echo yes || echo no)"
# no stick: the files stay
: > "$T/mounts"
reset; mk; run nemesis-uninstall scripts/preun.sh
check "preun: no stick, the files stay" "methods-1.txt rec-1.csv rec-2.csv.part" "$(ls "$HSR_STATE/out" | while read -r f; do printf '%s ' "$f"; done | sed 's/ $//')"

# update: the new package staged, run by an install: nothing touched
printf '/dev/block/vold/8:1 %s vfat rw 0 0\n' "$U" > "$T/mounts"
reset; mk; mkdir -p "$HSR_STAGE"; printf '[nemesis]\nid=hscan.recorder\n' > "$HSR_STAGE/NEMESIS.data"
run nemesis-install scripts/preun.sh
run nemesis-install scripts/postun.sh
check "update: recordings stay" 3 "$(ls "$HSR_STATE/out" | grep -c .)"
check "update: settings stay" yes "$([ -f "$HSR_STATE/config" ] && echo yes)"
check "update: nothing copied" no "$([ -d "$U/HscanRecorder" ] && echo yes || echo no)"
# ... but a stage left behind doesn't turn an uninstall into an update
run nemesis-uninstall scripts/preun.sh
check "stale stage + uninstall: exported" yes "$([ -f "$U/HscanRecorder/rec-1.csv" ] && echo yes)"

# the service: waits for Android and the app, then runs the recorder from the app's APK
reset; : > "$FAKE/app-installed"
(cd "$P" && "$SH" svc/rec.sh >> "$T/out" 2>&1)
check "rec: recorder started from the APK" "app_process CLASSPATH=/data/app/kr.hscan.recorder-1.apk /system/bin kr.hscan.recorder.Daemon $HSR_STATE" "$(grep app_process "$FAKE/calls")"
check "rec: state folder private" 700 "$(stat -c %a "$HSR_STATE")"

if [ $fails -gt 0 ]; then echo "--- script output"; cat "$T/out"; echo "$fails failed"; exit 1; fi
echo "hscan-recorder scripts: ok"
