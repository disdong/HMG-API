#!/system/bin/sh
# NEMESIS preinstall (root, the staged package as the working directory), before NEMESIS
# copies the package into place and installs its app.
umask 022
. ./scripts/common.sh

# The first hscan 기록기 was an HMG-API mod with the same app (kr.hscan.recorder): two
# copies would fight over it, so that one goes first.
if [ -f "${HSR_HMGAPI_MODS:-/data/hmgapi/mods}/hscan-recorder/mod.json" ]; then
    echo "hscan 기록기 is installed as an HMG-API mod on this head unit."
    echo "Remove it first in the HMG-API app (Mods > hscan 기록기 > Remove), then install this package."
    exit 1
fi

# The app is signed with a key of each build, so an app already there (an older build, or
# one left behind) can't be updated in place: remove it. The recorder's data isn't in the
# app, so nothing is lost.
case "$(pm path "$APP" 2>/dev/null)" in
    *package:*)
        r=$(pm uninstall "$APP" 2>&1)
        echo "removed the installed app first (new signing key): $r" ;;
esac

# On some cars NEMESIS's own install of a new app fails ("pm install failed") while the same
# install from /data/local/tmp works (Battery Watchdog, issue 13). So with Android up,
# install it from there first, the way NEMESIS does (sys.boot_completed 0 for the call:
# the firmware only takes non-OEM signatures then); NEMESIS's install then only updates
# it. Never stops the install: if this fails, NEMESIS tries as usual.
[ -f app/HscanRecorder.apk ] || exit 0
case "$(service check package 2>/dev/null)" in *": found"*) ;; *) exit 0 ;; esac
T=${HSR_TMP:-/data/local/tmp}/hscan-recorder-install.apk
cat app/HscanRecorder.apk > "$T" 2>/dev/null || { rm -f "$T"; exit 0; }
chmod 644 "$T"
b=$(getprop sys.boot_completed)
[ "$b" = 1 ] && setprop sys.boot_completed 0
r=$(pm install -r "$T" 2>&1)
[ "$b" = 1 ] && setprop sys.boot_completed 1
rm -f "$T"
case $r in
    *Success*) echo "installed the app" ;;
    *) echo "installing the app from /data/local/tmp didn't work, NEMESIS tries its own way: $r" ;;
esac
exit 0
