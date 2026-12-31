#!/usr/bin/env bash
# 측정 도구를 만들어 앱과 같은 열쇠로 서명한다. 마지막 줄에 만든 파일을 적는다.
#   scripts/android/driver/build.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
platform="$(ls -d "$sdk"/platforms/android-37* | sort -V | tail -1)/android.jar"
keystore="${MALGYEOL_SIGNING_DIR:-$HOME/Developments/.private-dev/malgyeol/signing}/malgyeol-release.p12"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}"
export JAVA_HOME
serial="${ADB_SERIAL:-any}"
out="$here/build/${serial//:/_}" # 기기 둘을 함께 재도 서로의 파일을 지우지 않는다
rm -rf "$out" && mkdir -p "$out/classes"

"$JAVA_HOME/bin/javac" --release 17 -Xlint:all,-options -cp "$platform" -d "$out/classes" "$here"/app/malgyeol/driver/*.java
"$tools/aapt2" link --manifest "$here/AndroidManifest.xml" -I "$platform" -o "$out/unsigned.apk"
"$tools/d8" --release --min-api 34 --lib "$platform" --output "$out" "$out"/classes/app/malgyeol/driver/*.class
(cd "$out" && zip -q unsigned.apk classes.dex)
"$tools/zipalign" -f 4 "$out/unsigned.apk" "$out/driver.apk"
# 비밀번호는 환경 변수로 넘겨 프로세스 목록에 보이지 않게 한다. 항목 이름은 build-logic 의 KeychainPassword 와 같다.
KEY_PASSWORD="$(security find-generic-password -s malgyeol-release-signing -a malgyeol -w)"
export KEY_PASSWORD
"$tools/apksigner" sign --ks "$keystore" --ks-key-alias malgyeol --ks-pass env:KEY_PASSWORD "$out/driver.apk"
echo "$out/driver.apk"
