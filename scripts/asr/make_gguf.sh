#!/bin/bash
# BF16 GGUF 에서 F16, Q8_0 을 직접 만들어 받은 것과 견준다.
#
#   scripts/asr/make_gguf.sh [출력 폴더]
#
# BF16 GGUF 자체는 check_gguf.py official 로 공식 체크포인트와 견준다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
published=$home/models/cohere-transcribe-2.0/gguf
out=${1:-$home/models/cohere-transcribe-2.0/gguf-local}
name=cohere-transcribe-2.0
build=$root/native/asr/build/host

cmake -S "$root/native/asr" -B "$build" -G Ninja -DMG_ASR_TOOLS=ON >/dev/null
cmake --build "$build" --target transcribe-quantize >/dev/null
quantize=$(find "$build" -name transcribe-quantize -type f | head -1)

mkdir -p "$out"
make_one() {
    "$quantize" "$published/$name-BF16.gguf" "$out/$name-$1.gguf" --quant "$1" >/dev/null
    echo "$1: $(uv run --project "$root/reference/asr" python "$root/scripts/asr/check_gguf.py" same \
        "$published/$name-$1.gguf" "$out/$name-$1.gguf")"
}
make_one F16 & f16=$!
make_one Q8_0 & q8=$!
wait $f16 && wait $q8
