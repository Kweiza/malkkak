#!/bin/bash
# 화자 배정 평가에 쓰는 자료를 받는다. 이미 있으면 확인만 한다.
#   fetch_assets.sh [ami-words|ami-dev|fleurs-dev|speaker-model ...]     (인자가 없으면 모두)
#
#   ami-words      AMI 사람 전사(단어마다 시각), CC-BY-4.0
#   ami-dev        AMI 개발 묶음 8 개의 Mix-Headset 과 정답 RTTM. 값을 고르는 데만 쓴다
#   fleurs-dev     FLEURS Korean 개발 묶음, CC-BY-4.0. 값을 고르는 데만 쓴다
#   speaker-model  FLEURS 에 화자 표시를 붙일 때만 쓰는 화자 임베딩(TitaNet-L), CC-BY-4.0. 앱에는 안 들어간다
#
# 시험 묶음(AMI test 16 개, FLEURS test)은 scripts/diar 와 scripts/asr 의 fetch_assets 가 받는다.
# AMI 미러가 자주 503 을 주므로 세 개씩만 받고 다시 시도한다.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
ami=$home/datasets/ami
fleurs=$home/datasets/fleurs-ko_kr
hf=https://huggingface.co

lock() { python3 -c 'import json,sys
v = json.load(open(sys.argv[1]))
for k in sys.argv[2:]: v = v[k]
print(v)' "$here/assets.lock.json" "$@"; }

download() {  # URL 파일. 끊기면 이어 받는다
  local url=$1 file=$2
  [ -f "$file" ] && return
  mkdir -p "$(dirname "$file")"
  for _ in $(seq 1 60); do
    curl -sfL -m 1200 -C - -o "$file.part" "$url" && mv "$file.part" "$file" && return
    sleep 5
  done
  echo "받지 못했다: $file (다시 부르면 이어 받는다)" >&2
  return 1
}

verify() { (cd "$home" && grep "$1" "$here/assets.sha256" | shasum -a 256 -c --quiet -) && echo "확인: $1"; }

ami-words() {
  download "$(lock ami-words url)" "$ami/ami_public_manual_1.6.2.zip"
  verify ami_public_manual
  [ -d "$ami/manual-1.6.2/words" ] ||
    unzip -q "$ami/ami_public_manual_1.6.2.zip" 'words/*' 'corpusResources/meetings.xml' LICENCE.txt -d "$ami/manual-1.6.2"
}

ami-dev() {
  export -f download
  export ami
  mkdir -p "$ami/mhm-dev" "$ami/rttm-dev"
  lock ami-dev meetings | xargs -n 1 -P 3 bash -c '
    download "https://groups.inf.ed.ac.uk/ami/AMICorpusMirror//amicorpus/$1/audio/$1.Mix-Headset.wav" "$ami/mhm-dev/$1.Mix-Headset.wav"' _
  verify mhm-dev
  local commit
  commit=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["diar-forced-alignment"]["commit"])' "$here/../diar/assets.lock.json")
  git -C "$home/third_party/diar-forced-alignment" archive "$commit" AMI/dev | tar -x --strip-components 2 -C "$ami/rttm-dev"
}

fleurs-dev() {
  local base
  base=$hf/datasets/google/fleurs/resolve/$(lock fleurs-dev revision)/data/ko_kr
  download "$base/dev.tsv" "$fleurs/dev.tsv"
  download "$base/audio/dev.tar.gz" "$fleurs/dev.tar.gz"
  verify fleurs-ko_kr/dev
  mkdir -p "$fleurs/audio"
  [ -d "$fleurs/audio/dev" ] || tar -xzf "$fleurs/dev.tar.gz" -C "$fleurs/audio"
}

speaker-model() {
  local name
  name=$(lock speaker-model file)
  download "$hf/$(lock speaker-model repo)/resolve/$(lock speaker-model revision)/$name" "$home/models/titanet-large/$name"
  verify titanet
}

[ $# -gt 0 ] || set -- ami-words ami-dev fleurs-dev speaker-model
for step in "$@"; do "$step"; done
