#!/usr/bin/env bash
# 빌드, 설치, 실행 확인을 한 번에 한다. 앱을 지우지 않으므로 기기에 있던 녹음은 그대로 남는다.
#
#   scripts/android/verify_device.sh -s <serial> [--build release|debug] [--edition online|offline] [--record | --transcript | --models | --update]
#
#   기본    설치하고 열어 홈 화면이 그려졌는지, 튕기지 않았는지 본다. 마이크를 켜지 않는다.
#   --record  실제로 녹음하는 시험(강제 종료와 복구 포함)까지 한다. debug 앱에서만 되고, 그 앱의 자료를 비운다.
#             진짜 폰에서는 ALLOW_DEVICE_MICROPHONE=1 을 함께 주어야 한다.
#   --transcript  전사가 끝난 녹음을 심어 두고 결과 화면, 홈의 찾기, 자주 쓰는 단어, 휴지통을 눌러 본다(고치기, 화자, 내보낸 내용, 옛 DB).
#             debug 앱에서만 되고, 그 앱의 자료를 비운다. 에뮬레이터에서만 돈다.
#   --models  이 컴퓨터의 시험 서버에서 모델을 받아 본다(켤 때의 안내, 연결 고르기, 끊김, 깨짐, 공간 부족, 앱이 죽음).
#             online debug 앱에서만 되고, 그 앱의 자료를 비운다. 에뮬레이터에서만 돈다.
#   --update  이 컴퓨터의 시험 서버에 새 버전을 물어 본다(배너, 받는 곳 열기, 닫기, 끄기). 조건은 --models 와 같다.
#
# 다른 일이 adb 서버를 다시 띄워도 이어 간다. 진짜 폰의 화면은 켜거나 풀지 않는다. 화면이 꺼져 있으면 설치까지만 하고
# 종료 코드 3 으로 끝난다(실행은 미검증). 앱이 녹음하거나 처리하는 중이면 건드리지 않는다.
set -euo pipefail

readonly ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
readonly SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
readonly ADB="$SDK/platform-tools/adb"
readonly ACTIVITY="app.malgyeol.MainActivity"

serial="" build="release" edition="online" suite="" needs_server=""
while [ $# -gt 0 ]; do
  case "$1" in
    -s) serial="$2"; shift 2 ;;
    --build) build="$2"; shift 2 ;;
    --edition) edition="$2"; shift 2 ;;
    --record) suite="RecordingFlowTest"; build="debug"; shift ;;
    --transcript) suite="TranscriptFlowTest FindFlowTest WordListFlowTest TrashFlowTest FullStorageFlowTest"; build="debug"; shift ;;
    --models) suite="ModelInstallTest ModelOfferTest"; build="debug"; edition="online"; needs_server=1; shift ;;
    --update) suite="UpdateFlowTest"; build="debug"; edition="online"; needs_server=1; shift ;;
    *) sed -n '2,14p' "$0"; exit 2 ;;
  esac
done
# 여러 기기가 붙어 있을 때 엉뚱한 기기를 건드리지 않도록 늘 이름을 받는다.
[ -n "$serial" ] || { echo "기기를 -s 로 정해 주세요."; "$ADB" devices; exit 2; }

package="app.malgyeol"
[ "$build" = debug ] && package="app.malgyeol.debug"

say() { printf '\n== %s\n' "$*"; }
fail() { printf '실패: %s\n' "$*" >&2; exit 1; }

readonly DONE="__끝__"
# 기기에서 끝까지 돌았다는 표시가 없으면 연결이 끊긴 것이라 다시 한다. 그래서 여러 번 해도 되는 명령만 부른다.
on_device() {
  local said
  for _ in $(seq 20); do
    said="$("$ADB" -s "$serial" shell "$*
echo $DONE" 2>/dev/null </dev/null | tr -d '\r')" || true
    if [[ "$said" == *"$DONE" ]]; then
      said="${said%"$DONE"}"
      [ -z "$said" ] || printf '%s\n' "${said%$'\n'}"
      return 0
    fi
    sleep 3
  done
  fail "기기가 답하지 않습니다: $1"
}
install() {
  local said
  for _ in 1 2 3 4 5; do
    said="$("$ADB" -s "$serial" install -r "$1" 2>&1)" && { echo "$(basename "$1") 설치"; return; }
    # 연결 문제가 아니라 시스템이 거절한 것이면 다시 해도 같다.
    [[ "$said" == *INSTALL_* ]] && break
    sleep 3
  done
  fail "설치하지 못했습니다: $(tail -1 <<<"$said")"
}
prop() { on_device getprop "$1"; }
# 앞의 명령이 내놓은 것에 $1 이 있는가. grep -q 는 찾자마자 끝나 앞의 명령을 죽이고, pipefail 은 그것을 「없다」로 읽는다.
has() { [[ "$(cat)" == *"$1"* ]]; }

battery() { on_device dumpsys battery | awk -F': ' -v key="$1" '$1 ~ "^ *"key"$" { print $2 + 0; exit }'; }
thermal() { on_device dumpsys thermalservice | awk -F': ' '/^Thermal Status/ { print $2 + 0; exit }'; }
condition() { echo "배터리 $(battery level)%, $(awk "BEGIN { print $(battery temperature) / 10 }")도, Thermal Status $(thermal)"; }

say "기기"
is_emulator="$(prop ro.boot.qemu)"
sdk="$(prop ro.build.version.sdk)"
echo "$(prop ro.product.model), Android $(prop ro.build.version.release) (API $sdk), $(prop ro.product.cpu.abi)"
[ "$sdk" -ge 34 ] || fail "Android 14(API 34) 이상이어야 합니다."
[ "$(prop ro.product.cpu.abi)" = arm64-v8a ] || fail "arm64-v8a 기기가 아닙니다."
condition
[ "$(battery level)" -ge 30 ] || fail "배터리가 30% 아래입니다."
[ "$(thermal)" -lt 3 ] || fail "기기가 뜨겁습니다."
if [ "$suite" = RecordingFlowTest ] && [ "$is_emulator" != 1 ] && [ "${ALLOW_DEVICE_MICROPHONE:-}" != 1 ]; then
  fail "진짜 폰에서 마이크를 켜려면 ALLOW_DEVICE_MICROPHONE=1 을 주세요."
fi
# DB 를 심는 sqlite3 는 에뮬레이터에만 있다.
if [[ "$suite" = TranscriptFlowTest* ]] && [ "$is_emulator" != 1 ]; then fail "결과 화면 시험은 에뮬레이터에서만 합니다."; fi
# 저장공간을 일부러 채우고 브라우저를 끄는 시험이 들어 있다.
if [ -n "$needs_server" ] && [ "$is_emulator" != 1 ]; then fail "시험 서버를 쓰는 시험은 에뮬레이터에서만 합니다."; fi

say "빌드 ($edition $build)"
variant="$(tr '[:lower:]' '[:upper:]' <<<"${edition:0:1}")${edition:1}$(tr '[:lower:]' '[:upper:]' <<<"${build:0:1}")${build:1}"
tasks=(":app:assemble$variant")
[ -n "$suite" ] && tasks+=(":app:e2e:assembleDebug")
(cd "$ROOT" && ./gradlew -q "${tasks[@]}")
apk="$ROOT/app/build/outputs/apk/$edition/$build/app-$edition-$build.apk"
aapt2="$(ls -d "$SDK"/build-tools/*/aapt2 | sort -V | tail -1)"
"$aapt2" dump permissions "$apk" | has 'android.permission.INTERNET' && has_internet=true || has_internet=false
[ "$has_internet" = "$([ "$edition" = online ] && echo true || echo false)" ] || fail "$edition 판의 인터넷 권한이 어긋납니다."
echo "$(basename "$apk") $(($(stat -f %z "$apk" 2>/dev/null || stat -c %s "$apk") / 1024 / 1024))MB, 인터넷 권한 $has_internet"
# 새 버전을 묻는 코드는 online 판에만 들어간다.
asks="$(unzip -p "$apk" 'classes*.dex' | LC_ALL=C grep -ac 'api.github.com' || true)"
[ "$([ "$asks" -gt 0 ] && echo true || echo false)" = "$has_internet" ] || fail "$edition 판에 새 버전을 묻는 주소가 든 dex 줄이 $asks 개입니다."

say "설치"
# 덮어 깔면 도는 앱이 꺼진다.
if on_device dumpsys activity services "$package" | has 'isForeground=true'; then fail "앱이 녹음하거나 처리하는 중입니다."; fi
# 앱이 떠 있을 때 덮어 깔면 시스템이 앱을 다시 띄운다. 그것이 아래의 실행과 겹치면 홈이 떴는지 알 수 없다.
on_device am force-stop "$package"
install "$apk"

if [ "$is_emulator" = 1 ]; then
  on_device "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; cmd statusbar collapse"
elif ! on_device "dumpsys power" | has 'mWakefulness=Awake' || on_device "dumpsys activity activities" | has 'mKeyguardShowing=true'; then
  echo "화면이 꺼져 있거나 잠겨 있어 실행은 확인하지 않았습니다(미검증). 화면을 켠 뒤 다시 돌려 주세요."
  exit 3
fi

say "실행"
on_device am force-stop "$package"
started_at="$(on_device "date '+%m-%d %H:%M:%S.000'")"
on_device am start -W -n "$package/$ACTIVITY" | grep -E 'Status|LaunchState|TotalTime'
drawn=""
for _ in $(seq 20); do
  # 첫 목록이 그려지면 앱이 시스템에 알린다. 화면 내용을 읽지 않고도 홈이 떴는지 안다.
  drawn="$(on_device "logcat -d -T '$started_at' -s ActivityTaskManager:I -e 'Fully drawn $package/'" | grep 'Fully drawn' | tail -1 || true)"
  [ -n "$drawn" ] && break
  sleep 0.5
done
[ -n "$drawn" ] || fail "홈 화면이 그려졌다는 신호가 오지 않았습니다."
echo "홈 화면 표시: ${drawn##*: }"
sleep 5
pid="$(on_device pidof "$package")"
[ -n "$pid" ] || fail "앱이 5초 안에 꺼졌습니다."
if on_device "logcat -d -b crash -T '$started_at'" | has "Process: $package,"; then fail "튕긴 기록이 있습니다."; fi
echo "5초 뒤에도 살아 있음 (pid $pid), 튕긴 기록 없음"

if [ -n "$needs_server" ]; then
  # adb 서버가 다시 뜨면 이 길도 사라지므로 시험하는 동안에도 부른다. 이미 있으면 그대로다.
  reach_server() { "$ADB" -s "$serial" reverse tcp:8099 tcp:8099 >/dev/null 2>&1 || true; }
  python3 "$ROOT/scripts/models/test_server.py" --port 8099 &
  server_pid=$!
  trap 'kill "$server_pid" 2>/dev/null; wait "$server_pid" 2>/dev/null || true; "$ADB" -s "$serial" reverse --remove tcp:8099 2>/dev/null || true' EXIT
  # 첫 시험부터 서버를 부른다. 열린 뒤에 시작한다.
  for _ in $(seq 50); do (: <>/dev/tcp/127.0.0.1/8099) 2>/dev/null && break; sleep 0.2; done
  reach_server
fi

if [ -n "$suite" ]; then
  say "$suite"
  classes="${suite// /,app.malgyeol.e2e.}"
  install "$ROOT/app/e2e/build/outputs/apk/debug/e2e-debug.apk"
  # 연결이 끊겨도 시험이 함께 끝나지 않도록 기기 안에서 떼어 돌리고, 결과 파일을 읽어 나온 데까지 보인다.
  # 합격은 끝에 나오는 OK 로만 가린다.
  report="/data/local/tmp/malgyeol_e2e_$$.txt" # 앞서 돌다 만 것의 결과를 읽지 않게 이름을 달리한다
  command="am instrument -w -e targetPackage $package -e class app.malgyeol.e2e.$classes app.malgyeol.e2e/androidx.test.runner.AndroidJUnitRunner"
  on_device "[ -f $report.busy ] || { touch $report.busy; : >$report; setsid nohup sh -c '$command >$report 2>&1; echo $DONE.시험 >>$report' >/dev/null 2>&1 </dev/null & }"
  shown=0 passed="" ended=""
  while [ -z "$ended" ]; do
    sleep 3
    [ -z "$needs_server" ] || reach_server
    while IFS= read -r line; do
      shown=$((shown + 1))
      [[ "$line" == "OK ("* ]] && passed=1
      [[ "$line" == "$DONE.시험" ]] && { ended=1; continue; }
      [[ "$line" =~ ^[[:space:]]*(at\ .*)?$ ]] || echo "$line"
    done < <(on_device "head -n \$(wc -l <$report) $report | tail -n +$((shown + 1))")
  done
  on_device "rm -f $report $report.busy"
  [ -n "$passed" ] || fail "$suite 를 끝까지 통과하지 못했습니다."
fi

say "정리"
on_device am force-stop "$package"
condition
echo "통과"
