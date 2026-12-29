#!/bin/bash
# 기기의 NPU 로 encoder 를 돌리고, 그 출력을 공식 decoder 에 넣어 공식 추론과 견준다.
#
#   ADB_SERIAL=<기기> scripts/npu/evaluate.sh <이름> <WAV 목록> <결과 폴더> [mg-npu 옵션...]
#
# 결과 폴더에 out.jsonl(기기의 시간), saved(텐서), text.jsonl(전사)을 쓴다. BASE 는 견줄 공식 결과 JSONL.
set -euo pipefail

name=$1 list=$2 out=$3
shift 3
root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
inputs=$home/models/npu/inputs-$(basename "$list" .list)
export TQDM_DISABLE=1

[ -s "$inputs/items" ] || uv run -q --project "$root/reference/npu" python "$root/reference/npu/make_inputs.py" "$inputs" --list "$list"
python3 "$root/scripts/npu/run_on_device.py" "$name" "$inputs" "$inputs/items" "$out" -- "$@"
uv run -q --project "$root/reference/npu" python "$root/reference/npu/transcribe_npu.py" "$out/saved" --list "$list" --out "$out/text.jsonl" --engine "npu-$name"
uv run -q --project "$root/bench/asr" python "$root/bench/asr/score.py" \
    "공식 FP32=${BASE:-$home/datasets/asr-runs/fleurs/official-fp32.jsonl}" "NPU $name=$out/text.jsonl"
