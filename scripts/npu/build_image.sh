#!/bin/bash
# 문맥 바이너리를 만드는 컨테이너 이미지(malgyeol-qnn)를 짓는다. 먼저 scripts/npu/fetch_assets.py 로 wheel 을 받는다.
# 이미지에는 QNN 라이브러리가 들어 있다. 이 컴퓨터 밖으로 내보내지 않는다.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
context=$(mktemp -d)
trap 'rm -r "$context"' EXIT
ln "$home"/third_party/qnn/dist/onnxruntime_qnn-2.9.0-cp312-cp312-manylinux_2_35_x86_64.whl "$context/"
cp "$here/Dockerfile" "$context/"
docker build -q --platform linux/amd64 -t malgyeol-qnn:2.9.0-amd64 "$context"
