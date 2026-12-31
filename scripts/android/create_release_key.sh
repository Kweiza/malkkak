#!/usr/bin/env bash
# 릴리스 서명 열쇠를 처음 한 번 만든다. 이미 있으면 아무것도 바꾸지 않는다.
#
#   scripts/android/create_release_key.sh
#
# 열쇠 파일은 저장소 밖에, 비밀번호는 macOS 로그인 키체인에 둔다. 비밀번호는 화면에도 명령 인자에도 나오지 않는다.
# 열쇠나 비밀번호를 잃으면 이미 깐 앱을 업데이트할 수 없다. 둘 다 따로 백업해 둔다.
set -euo pipefail

readonly FOLDER="${MALGYEOL_SIGNING_DIR:-$HOME/Developments/.private-dev/malgyeol/signing}"
readonly KEYSTORE="$FOLDER/malgyeol-release.p12"
# build-logic 의 KeychainPassword 와 같아야 한다.
readonly SERVICE="malgyeol-release-signing"
readonly ACCOUNT="malgyeol"

if [ -e "$KEYSTORE" ]; then echo "이미 있습니다: $KEYSTORE"; exit 1; fi
if security find-generic-password -s "$SERVICE" -a "$ACCOUNT" >/dev/null 2>&1; then
  echo "키체인에 $SERVICE 항목이 이미 있습니다. 열쇠 파일만 잃은 것이면 백업에서 되돌리세요."
  exit 1
fi

umask 077
mkdir -p "$FOLDER"
KEY_PASSWORD="$(openssl rand -hex 32)"
export KEY_PASSWORD
keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -alias "$ACCOUNT" \
  -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 10950 \
  -dname "CN=malgyeol" -storepass:env KEY_PASSWORD 2>/dev/null
# 대화형으로 넘겨 비밀번호가 프로세스 목록에 보이지 않게 한다.
printf 'add-generic-password -s "%s" -a "%s" -w "%s"\n' "$SERVICE" "$ACCOUNT" "$KEY_PASSWORD" | security -i >/dev/null

# 키체인에서 되읽은 값으로 열쇠가 열리는지 확인한다.
KEY_PASSWORD="$(security find-generic-password -s "$SERVICE" -a "$ACCOUNT" -w)"
echo "만들었습니다: $KEYSTORE"
echo "비밀번호는 로그인 키체인의 $SERVICE 항목에 있습니다."
keytool -list -v -keystore "$KEYSTORE" -storepass:env KEY_PASSWORD | grep -E 'SHA256:|until:'
