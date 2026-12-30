#!/bin/bash
# ONNX 조각을 칩 하나에서 도는 문맥 바이너리로 바꾼다. x86-64 Linux 컨테이너를 맥에서 에뮬레이션해 돌린다.
#
#   scripts/npu/compile_context.sh <칩> <폴더> <조각 이름> [EP 옵션=값 ...]
#
# 칩은 SM8650 처럼 적는다. 아는 것은 scripts/npu/context.lock.json 의 chips 에 있다.
# <폴더>/<조각 이름>.onnx 를 읽어 <조각 이름>_ctx.onnx 와 <조각 이름>_ctx_qnn.bin 을 쓴다.
# 먼저 scripts/npu/build_image.sh 로 이미지를 만든다. MEMORY, CPUS 로 컨테이너의 몫을 정한다.
# 컴파일에는 인터넷이 필요 없으므로 컨테이너의 네트워크를 끊는다.
set -euo pipefail

chip=$1 folder=$(cd "$2" && pwd) name=$3
shift 3
here=$(cd "$(dirname "$0")" && pwd)
rm -f "$folder/${name}_ctx.onnx" "$folder/${name}_ctx_qnn.bin"
docker run --rm --network none --platform linux/amd64 --cpus "${CPUS:-4}" --memory "${MEMORY:-10g}" --memory-swap "${MEMORY:-10g}" \
    -v "$here:/scripts:ro" -v "$folder:/work" malgyeol-qnn:2.9.0-amd64 \
    python /scripts/compile_context.py "$chip" "/work/$name.onnx" "/work/${name}_ctx.onnx" "$@" 2>&1 |
    grep -v -E 'File mapped weights|LIBNATIVE' | cut -c1-600
ls -l "$folder/${name}_ctx.onnx" "$folder/${name}_ctx_qnn.bin" | awk '{ print $5, $9 }'
