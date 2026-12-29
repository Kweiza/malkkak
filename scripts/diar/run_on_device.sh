#!/bin/bash
# 연결된 기기의 CPU 에서 같은 엔진을 돌려 결과, 속도, 메모리를 잰다.
#   MG_DEVICE=<adb 일련번호> run_on_device.sh tests            자동 시험을 기기에서
#   MG_DEVICE=<...> run_on_device.sh threads "1 2 3 4 5 6 8"   짧은 음성으로 스레드 수 비교
#   MG_DEVICE=<...> run_on_device.sh meetings 4 ES2004a EN2002a   회의 전체, 스레드 4 개
# 먼저 scripts/diar/build_android.sh. MG_DEVICE_LOCK 에 폴더 이름을 주면 그 폴더를 만들어 기기를
# 잡고 끝나면 지운다. 배터리 30 % 아래이거나 Thermal Status 가 3 이상이면 멈춘다.
# 끝나면 기기에 올린 것을 지운다. 이어서 또 돌릴 때는 MG_KEEP=1 로 남겨 다시 보내지 않는다.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
adb=${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}
build=$root/native/diar/build/android-arm64
model=$home/models/nemotron-3-diarization/gguf/nemotron3-diar-${WEIGHTS:-bf16}.gguf
remote=/data/local/tmp/malgyeol/mg-diar-engine
out=$home/datasets/diar-native/device-${WEIGHTS:-bf16}
device() { "$adb" -s "${MG_DEVICE:?MG_DEVICE 에 adb 일련번호를 넣는다}" "$@" < /dev/null; }

release() {
  [ -n "${MG_KEEP:-}" ] || device shell rm -rf "$remote" || true
  if [ -n "${locked:-}" ]; then rm -f "$MG_DEVICE_LOCK/owner"; rmdir "$MG_DEVICE_LOCK"; fi
}
if [ -n "${MG_DEVICE_LOCK:-}" ]; then
  mkdir "$MG_DEVICE_LOCK" 2>/dev/null || { echo "다른 작업이 기기를 쓰고 있다: $MG_DEVICE_LOCK"; exit 75; }
  locked=1
  echo mg-diar-engine > "$MG_DEVICE_LOCK/owner"
fi
trap release EXIT
trap 'exit 130' INT TERM

health() {  # 배터리 %, 온도, Thermal Status 를 한 줄로. 한도를 넘으면 멈춘다.
  local level temp status
  read -r level temp < <(device shell dumpsys battery | tr -d '\r' |
    awk '$1 == "level:" {l = $2} $1 == "temperature:" {t = $2} END {print l, t / 10}')
  status=$(device shell dumpsys thermalservice | tr -d '\r' | awk -F': ' '/^Thermal Status/ {print $2; exit}')
  echo "배터리 $level %, ${temp} °C, Thermal Status $status" >&2
  [ "$level" -ge 30 ] && [ "$status" -lt 3 ] || { echo "한도를 넘어 멈춘다" >&2; exit 1; }
}
push() { device push -q --sync "$1" "$remote/$2" > /dev/null; }
run() {  # 입력 이름, 출력 이름, 스레드 수
  # 도는 동안에도 3 초마다 보고, Thermal Status 가 3 이 되면 그 프로세스만 끝낸다.
  device shell "cd $remote || exit 1
    ./mg-diar --model model.gguf --wav $1 --out out.f32 --threads $3 & p=\$!; top=0
    while kill -0 \$p 2> /dev/null; do
      s=\$(dumpsys thermalservice | sed -n 's/^Thermal Status: //p' | head -1)
      [ \"\$s\" -gt \$top ] && top=\$s
      [ \$top -ge 3 ] && kill \$p
      sleep 3
    done
    echo \"스레드 $3, 도는 동안 가장 높은 Thermal Status \$top\" >&2; wait \$p" |
    tr -d '\r' > "$out/$2.json.part"
  device pull "$remote/out.f32" "$out/$2.f32" > /dev/null
  mv "$out/$2.json.part" "$out/$2.json"
  cat "$out/$2.json"
}

mode=${1:?tests, threads, meetings 가운데 하나}
shift
health
mkdir -p "$out"
device shell mkdir -p "$remote"
push "$model" model.gguf
case $mode in
  tests)
    push "$home/datasets/ami/mhm/ES2004a.Mix-Headset.wav" speech.wav
    for f in "$root"/native/diar/tests/fixtures/*.bin; do push "$f" "$(basename "$f")"; done
    for t in test_speaker_cache test_mel test_engine; do push "$build/tests/$t" "$t"; done
    failed=0
    while read -r line; do
      if device shell "cd $remote && chmod 755 test_* && ./$line"; then echo "통과: $line"
      else echo "실패: $line"; failed=1; fi
    done <<'T'
test_speaker_cache
test_speaker_cache speaker_cache_offline.bin
test_speaker_cache speaker_cache_crowded.bin
test_speaker_cache speaker_cache_small.bin
test_mel model.gguf mel.bin
test_engine reference model.gguf speech.wav engine.bin
test_engine chunk_sizes model.gguf speech.wav
test_engine flush model.gguf speech.wav
test_engine save_restore model.gguf speech.wav
test_engine cancel model.gguf speech.wav
test_engine errors model.gguf speech.wav
T
    health
    exit $failed ;;
  threads)
    push "$build/mg-diar.stripped" mg-diar
    device shell chmod 755 "$remote/mg-diar"
    push "$home/datasets/diar-smoke/ex.wav" ex.wav
    for n in ${1:-1 2 3 4 5 6 8}; do run ex.wav "threads-$n" "$n"; done
    health ;;
  meetings)
    threads=$1
    shift
    push "$build/mg-diar.stripped" mg-diar
    device shell chmod 755 "$remote/mg-diar"
    for m in "$@"; do
      push "$home/datasets/ami/mhm/$m.Mix-Headset.wav" in.wav
      run in.wav "$m.Mix-Headset" "$threads"
      health
    done ;;
  *) echo "모르는 방식: $mode"; exit 1 ;;
esac
