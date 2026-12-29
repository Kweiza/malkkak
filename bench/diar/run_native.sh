#!/bin/bash
# 여러 WAV 를 네이티브 엔진으로 돌린다. 프로세스마다 스레드 1 개라 바쁜 PC 에서도 결과와 속도가 안정적이다.
#   run_native.sh <mg-diar> <model.gguf> <출력 폴더> <동시 개수> a.wav b.wav ...
# 환경 변수 PRESET(기본 offline). 이미 끝난 파일은 건너뛴다. 엔진, 모델, 설정이 하나라도 다르면
# 옛 결과와 섞이지 않게 멈춘다.
set -euo pipefail
set -m  # 뒤로 보낸 xargs 가 제 프로세스 묶음을 갖게 한다
bin=$1 model=$2 out=$3 jobs=$4
shift 4
mkdir -p "$out"
run=$(shasum -a 256 "$bin" "$model" | cut -c 1-64; echo "${PRESET:-offline}")
if compgen -G "$out/*.json" > /dev/null && [ "$run" != "$(cat "$out/run.txt" 2>/dev/null)" ]; then
  echo "$out 에는 다른 엔진, 모델, 설정의 결과가 있다. 다른 폴더를 주거나 그 폴더를 비운다." >&2
  exit 1
fi
echo "$run" > "$out/run.txt"
export bin model out PRESET="${PRESET:-offline}"
# 이 스크립트를 멈추면 xargs 가 남은 목록을 혼자 이어 가지 않도록 그 묶음째 끝낸다.
trap 'kill -- -$(jobs -p); exit 130' INT TERM
printf '%s\0' "$@" | xargs -0 -n 1 -P "$jobs" bash -c '
  name=$(basename "$1" .wav)
  [ -f "$out/$name.json" ] && exit 0
  "$bin" --model "$model" --wav "$1" --out "$out/$name.f32" --preset "$PRESET" --threads 1 \
    > "$out/$name.json.part" && mv "$out/$name.json.part" "$out/$name.json"
' _ &
wait $!
