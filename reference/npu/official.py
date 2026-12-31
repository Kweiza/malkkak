"""공식 체크포인트를 여는 한 곳. 다른 스크립트가 함께 쓴다."""

from __future__ import annotations

import os
from pathlib import Path

import torch
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

ROOT = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
MODEL = ROOT / "models/cohere-transcribe-2.0/official"
SAMPLE_RATE = 16000
FULL_FRAMES = 3504  # 공식 분할의 최대 조각 35초(3,501 프레임)를 담는 가장 작은 8의 배수


def load_model(device: str = "cpu", dtype=torch.float32):
    return AutoModelForSpeechSeq2Seq.from_pretrained(MODEL, dtype=dtype).to(device).eval()


def load_processor():
    return AutoProcessor.from_pretrained(MODEL)


def best_device() -> str:
    return "mps" if torch.backends.mps.is_available() else "cpu"
