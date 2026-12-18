#!/system/bin/sh
# NEMESIS service hscan.recorder/rec: root, started at boot and after an install, restarted
# when it stops (mode=restart). It runs the recorder (kr.hscan.recorder.Daemon) from the
# installed app's APK with app_process, as root, so it can reach hscan and the USB stick.
# What it prints is in NEMESIS Manager > Logs (hscan.recorder/rec).
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
export LD_LIBRARY_PATH=/vendor/lib:/system/lib
[ -n "$HSR_TEST_PATH" ] && PATH=$HSR_TEST_PATH:$PATH:/usr/bin:/bin   # off-car tests only (scripts-test.sh)
umask 077
STATE=${HSR_STATE:-/data/nemesis/state/hscan.recorder}
APP=kr.hscan.recorder
mkdir -p "$STATE"
chmod 700 "$STATE"
log() { echo "rec.sh: $*"; }
uptime_s() { read -r up rest < /proc/uptime; echo "${up%%.*}"; }

# Restarted within 30 s of the last start (the recorder stopped at once): wait 30 s
# first, so a recorder that can't start doesn't spin.
now=$(uptime_s)
last=0
[ -f "$STATE/last-start" ] && read -r last < "$STATE/last-start"
case $last in ''|*[!0-9]*) last=0 ;; esac
if [ "$last" -le "$now" ] && [ $((now - last)) -lt 30 ]; then
    log "restarted within 30 s of the last start: waiting 30 s"
    sleep 30
fi
uptime_s > "$STATE/last-start"

# Android up: the package manager answers
n=0
while :; do
    case "$(service check package 2>/dev/null)" in *": found"*) break ;; esac
    [ $n = 0 ] && log "waiting for Android"
    n=1
    sleep 5
done

# At boot: also wait until Android says it finished booting, then 20 s more. Started
# earlier than that (v0.2.0) the recorder ran but the app couldn't reach it, while the
# same recorder started after the install could (K7, Korean 260902).
n=0
while [ "$(getprop sys.boot_completed)" != 1 ] && [ $n -lt 60 ]; do
    [ $n = 0 ] && log "waiting for the end of boot"
    n=$((n + 1))
    sleep 5
done
if [ "$(uptime_s)" -lt 180 ]; then sleep 20; fi

# the app: the recorder runs from its APK
n=0
while :; do
    p=$(pm path "$APP" 2>/dev/null)
    case $p in package:*) break ;; esac
    [ $n = 0 ] && log "the app ($APP) isn't installed yet: waiting"
    n=$((n + 1))
    if [ $n -ge 60 ]; then
        log "the app ($APP) still isn't installed after 10 minutes: reinstall hscan.recorder in NEMESIS Manager"
        exit 1
    fi
    sleep 10
done
APK=${p#package:}
APK=${APK%%[!a-zA-Z0-9/._-]*}
log "starting the recorder from $APK"
export CLASSPATH=$APK
exec app_process /system/bin kr.hscan.recorder.Daemon "$STATE"
