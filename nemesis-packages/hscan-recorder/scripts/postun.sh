#!/system/bin/sh
# NEMESIS postuninstall: removes the recorder's folder, except recordings that never
# reached a USB stick (preun.sh says so). Skipped on an update. Self-contained: the
# package's folder may already be gone.
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin:$PATH
[ -n "$HSR_TEST_PATH" ] && PATH=$HSR_TEST_PATH:$PATH   # off-car tests only (scripts-test.sh)
ID=hscan.recorder
APP=kr.hscan.recorder
STATE=${HSR_STATE:-/data/nemesis/state/$ID}
STAGE=${HSR_STAGE:-/data/local/tmp/nemesis/stage/$ID}
case "$(cat /proc/$PPID/cmdline 2>/dev/null)" in
    *uninstall*) ;;
    *) grep -q "^id=$ID\$" "$STAGE/NEMESIS.data" 2>/dev/null && exit 0 ;;
esac
case "$(pm path "$APP" 2>/dev/null)" in *package:*) pm uninstall "$APP" >/dev/null 2>&1 ;; esac
kept=""
for f in "$STATE"/out/*; do [ -f "$f" ] && kept=1; done
if [ -n "$kept" ]; then
    for f in "$STATE"/*; do [ "$f" = "$STATE/out" ] || rm -rf "$f"; done
    echo "kept $STATE/out: recordings that weren't exported"
else
    rm -rf "$STATE"
    echo "removed $STATE"
fi
exit 0
