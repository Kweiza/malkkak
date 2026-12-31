"""설정표가 세 곳(모델 카드, 공식 추론 스크립트, 네이티브 엔진)에서 같은지 본다."""
import json
import os
import re
import subprocess
import sys

import pytest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(ROOT, "reference", "diar"))
from presets import PRESETS

CARD = os.path.expanduser("~/Developments/malgyeol/models/nemotron-3-diarization/README.md")
ENGINE = os.path.join(ROOT, "native", "diar", "build", "pc", "mg-diar")
CARD_NAMES = {
    "Very high latency (offline)": "offline",
    "Low latency": "low_latency",
    "Very low latency": "very_low_latency",
    "Ultra-low latency": "ultra_low_latency",
}


@pytest.mark.skipif(not os.path.exists(CARD), reason="모델 카드가 없다")
def test_same_as_model_card():
    with open(CARD) as f:
        table = f.read().split("recommended configurations for different scenarios")[1].split("[!Note]")[0]
    found = {}
    for row in re.findall(r"^\|(.+)\|\s*$", table, re.M):
        cells = [c.strip() for c in row.split("|")]
        if cells[0] in CARD_NAMES:
            found[CARD_NAMES[cells[0]]] = tuple(map(int, cells[2:7]))
    # 모델 카드 열 순서: SPKCACHE_LEN, FIFO_LEN, CHUNK_LEN, RIGHT_CONTEXT, UPDATE_PERIOD
    assert found == PRESETS


@pytest.mark.skipif(not os.path.exists(ENGINE), reason="네이티브 엔진을 빌드하지 않았다")
def test_same_as_native_engine():
    out = subprocess.run([ENGINE, "--print-presets"], capture_output=True, text=True, check=True).stdout
    assert {k: tuple(v) for k, v in json.loads(out).items()} == PRESETS
