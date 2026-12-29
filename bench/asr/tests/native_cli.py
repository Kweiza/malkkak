"""모델을 쓰는 시험이 함께 쓰는 것: 빌드한 mg-asr 를 돌려 결과를 읽는다. 없는 것이 있으면 건너뛴다."""

import json
import os
import subprocess
from pathlib import Path

import pytest

from runs import HOME

REPO = Path(__file__).resolve().parents[3]
CLI = Path(os.environ.get("MG_ASR_CLI", REPO / "native/asr/build/host/mg-asr"))
MODELS = HOME / "models/cohere-transcribe-2.0"
BACKEND = os.environ.get("MG_ASR_TEST_BACKEND", "cpu")
THREADS = os.environ.get("MG_ASR_TEST_THREADS", "0")  # 바쁜 컴퓨터에서 CPU 로 돌릴 때는 줄여야 빨리 끝난다


def transcribe(precision, *options, audio, needs=()):
    """파일마다 결과 하나. audio 가 비었거나 needs 의 파일이 없으면 시험을 건너뛴다."""
    model = MODELS / f"gguf/cohere-transcribe-2.0-{precision}.gguf"
    missing = [path.name for path in (CLI, model, *needs) if not path.exists()]
    if missing or not audio:
        pytest.skip(f"없는 것이 있다: {', '.join(missing) or '음성'}")
    if precision == "F16" and BACKEND == "cpu":
        pytest.skip("F16 을 CPU 로 돌리면 F32 로 올려 약 13 GB 를 쓴다")
    command = [CLI, "--model", model, "--backend", BACKEND, "--threads", THREADS, *options, *audio]
    done = subprocess.run([str(part) for part in command], check=True, capture_output=True, text=True)
    results = [json.loads(line) for line in done.stdout.splitlines()]
    assert len(results) == len(audio)
    return results
