#!/bin/bash
# 여러 WAV 를 전사 엔진으로 돌려 녹음마다 JSON 하나를 만든다.
# 이미 끝난 녹음은 건너뛴다. WAV 가 그때와 다르면(이름.sha256) 다시 돌린다.
#   run_asr.sh <mg-asr> <model.gguf> <언어> <출력 폴더> <동시 개수> a.wav b.wav ...
# 환경 변수 BACKEND(기본 metal). 엔진, 모델, 언어, backend 가 다르면 옛 결과와 섞이지 않게 멈춘다.
set -euo pipefail
set -m  # 멈출 때 xargs 묶음째 끝내려고 뒤로 보낸 일이 제 프로세스 묶음을 갖게 한다
bin=$1 model=$2 language=$3 out=$4 jobs=$5
shift 5
mkdir -p "$out"
run=$(shasum -a 256 "$bin" "$model" | cut -c 1-64; echo "$language ${BACKEND:-metal}")
if compgen -G "$out/*.json" > /dev/null && [ "$run" != "$(cat "$out/run.txt" 2>/dev/null)" ]; then
  echo "$out 에는 다른 엔진, 모델, 설정의 결과가 있다. 다른 폴더를 주거나 그 폴더를 비운다." >&2
  exit 1
fi
echo "$run" > "$out/run.txt"
export bin model language out BACKEND="${BACKEND:-metal}"
trap 'kill -- -$(jobs -p); exit 130' INT TERM
printf '%s\0' "$@" | xargs -0 -n 1 -P "$jobs" bash -c '
  name=$(basename "$1" .wav)
  sha=$(shasum -a 256 "$1" | cut -c 1-64)
  [ -f "$out/$name.json" ] && [ "$sha" = "$(cat "$out/$name.sha256" 2>/dev/null)" ] && exit 0
  rm -f "$out/$name.json"
  "$bin" --model "$model" --backend "$BACKEND" --language "$language" "$1" > "$out/$name.json.part" 2> "$out/$name.log" &&
    echo "$sha" > "$out/$name.sha256" && mv "$out/$name.json.part" "$out/$name.json"
' _ &
wait $!
