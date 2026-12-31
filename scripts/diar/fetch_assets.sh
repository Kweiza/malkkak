#!/bin/bash
# 화자 분리에 필요한 모델 · 소스 · 평가 자료를 고정한 판으로 받는다. 이미 있으면 확인만 한다.
#   fetch_assets.sh [model|sources|ami|env ...]     (인자가 없으면 model sources env)
# ami 는 AMI 시험 묶음 16 개의 Mix-Headset(약 1 GB, CC-BY-4.0)이다. 미러가 자주 503 을 줘서 다시 시도한다.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
lock() { python3 -c 'import json,sys
v = json.load(open(sys.argv[1]))
for k in sys.argv[2:]: v = v[k]
print(v if isinstance(v, str) else "\n".join(f"{a} {b}" for a, b in v.items()))' "$here/assets.lock.json" "$@"; }

model() {
  local dir=$home/models/nemotron-3-diarization
  mkdir -p "$dir/gguf"
  lock model files | while read -r name sha; do
    if [ ! -f "$dir/$name" ]; then
      curl -fL --retry 5 -C - -o "$dir/$name.part" \
        "https://huggingface.co/$(lock model repo)/resolve/$(lock model revision)/$name"
      mv "$dir/$name.part" "$dir/$name"
    fi
    echo "$sha  $dir/$name" | shasum -a 256 -c -
  done
}

checkout() {  # 이름, 폴더. 있는 체크아웃은 다른 일감도 쓰므로 바꾸지 않고 commit 이 있는지만 본다.
  local dir=$home/third_party/$2 commit
  commit=$(lock "$1" commit)
  [ -d "$dir/.git" ] || git clone -q --filter=blob:none "$(lock "$1" repo)" "$dir"
  git -C "$dir" cat-file -e "$commit^{commit}" 2>/dev/null || git -C "$dir" fetch -q origin "$commit"
  echo "$dir: $commit"
}

sources() {
  checkout transcribe-cpp transcribe.cpp
  checkout diar-forced-alignment diar-forced-alignment
  local rttm=$home/datasets/ami/rttm
  mkdir -p "$rttm"
  git -C "$home/third_party/diar-forced-alignment" archive "$(lock diar-forced-alignment commit)" AMI/test |
    tar -x --strip-components 2 -C "$rttm"
}

ami() {
  local dir=$home/datasets/ami/mhm m f
  mkdir -p "$dir"
  for m in EN2002{a,b,c,d} ES2004{a,b,c,d} IS1009{a,b,c,d} TS3003{a,b,c,d}; do
    f=$m.Mix-Headset.wav
    [ -f "$dir/$f" ] && continue
    for _ in $(seq 1 40); do
      curl -sf -m 900 -C - -o "$dir/$f.part" \
        "https://groups.inf.ed.ac.uk/ami/AMICorpusMirror//amicorpus/$m/audio/$f" &&
        mv "$dir/$f.part" "$dir/$f" && break
      sleep 5
    done
    [ -f "$dir/$f" ] || { echo "받지 못했다: $f (다시 부르면 이어 받는다)"; exit 1; }
  done
  (cd "$dir" && shasum -a 256 -c "$here/ami_mhm.sha256")
}

env() {  # 공식 추론용 Python. torch 2.16 은 NeMo 3.1.0 이 쓰는 torch.jit.script 가 없어 못 쓴다.
  local venv=$home/third_party/venv-diar
  [ -d "$venv" ] || uv venv -q --python 3.12 "$venv"
  uv pip install -q --python "$venv/bin/python" -r "$here/requirements.txt"
  echo "$venv"
}

for step in "${@:-model sources env}"; do
  for s in $step; do "$s"; done
done
