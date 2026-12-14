#!/system/bin/sh
# hscan 기록기: copies the app's finished files to the USB stick, then deletes them from
# the head unit. HMG-API runs it as root only when the app asks (start "manual"): the app
# itself can't write a USB stick on Android 4.4. Files still being written end in .part
# and are left alone. Output goes to the service log, which the app shows.
umask 022
SRC=/data/data/kr.hscan.recorder/files/out
DIR=HscanRecorder

# a folder named HscanRecorder on a stick that's in (HMG-API lists those it finds)
target=
for d in $(hmgapid usb); do
    if [ -d "$d" ]; then target=$d; break; fi
done
# none yet: make it on the first mounted stick
if [ -z "$target" ]; then
    for m in /mnt/media_rw/usb0 /mnt/media_rw/usb1 /mnt/media_rw/usb2 /storage/usb0 /storage/usb1 /storage/usb2; do
        if grep -q " $m " /proc/mounts; then
            [ -d "$m/$DIR" ] || mkdir "$m/$DIR"
            if [ -d "$m/$DIR" ]; then target=$m/$DIR; break; fi
        fi
    done
fi
if [ -z "$target" ]; then
    echo "RESULT no-usb"
    exit 0
fi

n=0
bad=0
for f in "$SRC"/*; do
    [ -f "$f" ] || continue
    name=${f##*/}
    case $name in *.part) continue ;; esac
    if cp "$f" "$target/$name" && cmp "$f" "$target/$name"; then
        rm "$f"
        n=$((n + 1))
        echo "copied $name"
    else
        bad=$((bad + 1))
        echo "failed $name"
    fi
done
sync
echo "RESULT ok $n $bad $target"
