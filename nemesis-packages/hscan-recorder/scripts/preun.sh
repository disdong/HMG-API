#!/system/bin/sh
# NEMESIS preuninstall. An update keeps everything (the recorder's folder isn't touched).
# A real uninstall first copies the files still on the head unit to a USB stick, if one
# is in: then nothing of the recorder stays behind.
umask 077
. ./scripts/common.sh
if is_update; then
    echo "update: the recordings and settings stay"
    exit 0
fi
if left; then
    export_left || echo "no USB stick: the files not yet exported stay in $STATE/out (reinstall to export them)"
fi
exit 0
