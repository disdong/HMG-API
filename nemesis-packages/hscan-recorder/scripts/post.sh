#!/system/bin/sh
# NEMESIS postinstall: the recorder's folder. NEMESIS starts the service (rec) itself
# after the install.
umask 077
. ./scripts/common.sh
mkdir -p "$STATE/out"
chmod 700 "$STATE" "$STATE/out"
echo "hscan.recorder installed: open the app (hscan 기록기) to see the recorder"
left && echo "files from before are still waiting for the stick: plug one in and tap USB로 내보내기"
exit 0
