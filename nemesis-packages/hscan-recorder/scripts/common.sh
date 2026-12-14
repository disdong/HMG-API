# shared by the package's scripts (sourced, not run)
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin:$PATH
[ -n "$HSR_TEST_PATH" ] && PATH=$HSR_TEST_PATH:$PATH   # off-car tests only (scripts-test.sh)
ID=hscan.recorder
APP=kr.hscan.recorder
STATE=${HSR_STATE:-/data/nemesis/state/$ID}
STAGE=${HSR_STAGE:-/data/local/tmp/nemesis/stage/$ID}

# NEMESIS updates a package by uninstalling the old one first, with the new one already
# staged. Never when the nemesis command running this is an uninstall: a stage left by an
# interrupted install mustn't turn an uninstall into an update.
is_update() {
    case "$(cat /proc/$PPID/cmdline 2>/dev/null)" in *uninstall*) return 1 ;; esac
    grep -q "^id=$ID\$" "$STAGE/NEMESIS.data" 2>/dev/null
}

# the USB stick's mount point, or nothing (the same rule as the recorder: a writable mount
# with "usb" in its path on a stick filesystem, the raw /mnt/media_rw one first)
usb_dir() {
    best=""
    while read -r dev mp fs opts rest; do
        case $mp in *usb*|*USB*) ;; *) continue ;; esac
        case $fs in vfat|exfat|texfat|sdfat|ntfs|tntfs|fuseblk|fuse) ;; *) continue ;; esac
        case ",$opts," in *,ro,*) continue ;; esac
        case $mp in /mnt/media_rw/*) echo "$mp"; return 0 ;; esac
        [ -z "$best" ] && best=$mp
    done < "${HSR_MOUNTS:-/proc/mounts}"
    [ -n "$best" ] && echo "$best"
}

# copies the recorder's finished files to the stick, checks each copy, deletes the original
export_left() {
    u=$(usb_dir)
    [ -n "$u" ] || return 1
    d=$u/HscanRecorder
    mkdir -p "$d" 2>/dev/null
    [ -d "$d" ] || return 1
    n=0
    for f in "$STATE"/out/*; do
        [ -f "$f" ] || continue
        case $f in *.part) continue ;; esac
        b=${f##*/}
        if cp "$f" "$d/$b" 2>/dev/null && cmp "$f" "$d/$b" >/dev/null 2>&1; then
            rm -f "$f"
            n=$((n + 1))
        else
            echo "couldn't copy $b to the stick: it stays on the head unit"
        fi
    done
    [ -f "$STATE/daemon.log" ] && cp "$STATE/daemon.log" "$d/daemon.log" 2>/dev/null
    sync
    echo "copied $n file(s) to $d"
    return 0
}

# files still waiting for the stick
left() {
    for f in "$STATE"/out/*; do [ -f "$f" ] && return 0; done
    return 1
}
