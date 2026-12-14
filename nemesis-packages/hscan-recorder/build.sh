#!/bin/sh
# Builds the NEMESIS package and a USB stick layout for it:
#   build.sh [out dir]          (default: out/hscan-recorder at the repo's top; out/ is never committed)
#   <out>/hscan.recorder-<v>.zip    the package itself (nemesis install, Package Store)
#   <out>/usb/                      copy what's inside to a stick's root: NEMESIS.data
#                                   (type=install) opens NEMESIS's install for packages/hscan.recorder.zip
# Needs ANDROID_HOME (build-tools and a platform android.jar), a JDK (javac, keytool) and zip.
# The app is signed with a key made for each build (no secret needed); pre.sh removes an
# installed app first, so a new build always installs over an old one.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
O=${1:-$HERE/../../out/hscan-recorder}
mkdir -p "$O"; O=$(cd "$O" && pwd)
V=$(cat "$HERE/VERSION")
case $V in *[!0-9.]*|.*|*.|*..*) echo "VERSION must be dotted numbers (NEMESIS's package-version): $V"; exit 1 ;; esac
IFS=. read -r a b c <<X
$V
X
CODE=$(( ${a:-0} * 10000 + ${b:-0} * 100 + ${c:-0} ))
[ -n "$ANDROID_HOME" ] || { echo "set ANDROID_HOME"; exit 1; }
ANDROID_JAR=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
[ -f "$ANDROID_JAR" ] && [ -x "$BT/d8" ] || { echo "no android.jar or build-tools under $ANDROID_HOME"; exit 1; }
echo "version $V (code $CODE), $(basename "$(dirname "$ANDROID_JAR")"), build-tools $(basename "$BT")"
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT

# ---- the app (screen + the recorder service's code) ----
A=$W/app
mkdir -p "$A/src" "$A/classes" "$A/dex"
cp -r "$HERE/app/java/." "$A/src/"
printf 'package kr.hscan.recorder;\n\nfinal class Version {\n    private Version() {}\n\n    static final String NAME = "%s";\n}\n' "$V" > "$A/src/kr/hscan/recorder/Version.java"
python3 - "$HERE/app/AndroidManifest.xml" "$A/AndroidManifest.xml" "$V" "$CODE" <<'PY'
import sys
s = open(sys.argv[1], encoding="utf-8").read().replace("@VERSION_CODE@", sys.argv[4]).replace("@VERSION@", sys.argv[3])
open(sys.argv[2], "w", encoding="utf-8").write(s)
PY
"$BT/aapt2" compile --dir "$HERE/app/res" -o "$A/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$A/AndroidManifest.xml" --min-sdk-version 19 --target-sdk-version 19 \
    -o "$A/base.apk" "$A/res.zip"
javac --release 8 -Xlint:-options -nowarn -encoding UTF-8 -cp "$ANDROID_JAR" -d "$A/classes" $(find "$A/src" -name '*.java')
"$BT/d8" --release --min-api 19 --lib "$ANDROID_JAR" --output "$A/dex" $(find "$A/classes" -name '*.class')
cp "$A/base.apk" "$A/unsigned.apk"
(cd "$A/dex" && zip -q -X "$A/unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$A/unsigned.apk" "$A/aligned.apk"
keytool -genkeypair -keystore "$A/key.p12" -storetype PKCS12 -storepass example -keypass example -alias app \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=hscan recorder build" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$A/key.p12" --ks-pass pass:example --min-sdk-version 19 \
    --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false \
    --out "$A/HscanRecorder.apk" "$A/aligned.apk"
"$BT/apksigner" verify --min-sdk-version 19 "$A/HscanRecorder.apk"

# ---- the package ----
zipdir() { (cd "$1" && export TZ=UTC LC_ALL=C && find . -type f | xargs touch -d 2026-01-01T00:00:00 && find . -type f | sed 's#^\./##' | sort | zip -q -X -D "$2" -@); }
P=$W/pkg
mkdir -p "$P/app"
sed "s/@VERSION@/$V/" "$HERE/NEMESIS.data.in" > "$P/NEMESIS.data"
cp -r "$HERE/scripts" "$HERE/svc" "$P/"
cp "$A/HscanRecorder.apk" "$P/app/"
cp "$HERE/USB-README.txt" "$P/README.txt"
PKG=$O/hscan.recorder-$V.zip
rm -f "$PKG"
zipdir "$P" "$PKG"

# ---- the stick ----
U=$O/usb
rm -rf "$U"
mkdir -p "$U/packages" "$U/HscanRecorder"
cp "$PKG" "$U/packages/hscan.recorder.zip"
printf '[nemesis]\nversion=1.0\ntype=install\npath=packages/hscan.recorder.zip\n' > "$U/NEMESIS.data"
cp "$HERE/USB-README.txt" "$U/사용법.txt"
printf '%s\r\n' "hscan 기록기가 내보낸 파일이 이 폴더에 들어옵니다." > "$U/HscanRecorder/README.txt"
cp "$A/HscanRecorder.apk" "$O/HscanRecorder-$V.apk"
echo "$PKG"
