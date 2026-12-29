"""공식 저장소에 든 한국어 기대 결과(tests/samples.json)와 네이티브 엔진을 견준다.

모델 파일이나 빌드한 mg-asr 가 없으면 건너뛴다. 기대 단어 시각은 공식이 CPU FP32 로
낸 것이라 양자화 모델에는 여유를 둔다.
"""

import json
import os
import subprocess
from pathlib import Path

import pytest

from runs import HOME

REPO = Path(__file__).resolve().parents[3]
CLI = Path(os.environ.get("MG_ASR_CLI", REPO / "native/asr/build/host/mg-asr"))
MODELS = HOME / "models/cohere-transcribe-2.0"
OFFICIAL_TESTS = MODELS / "official/tests"
BACKEND = os.environ.get("MG_ASR_TEST_BACKEND", "cpu")
THREADS = os.environ.get("MG_ASR_TEST_THREADS", "0")  # 바쁜 컴퓨터에서 CPU 로 돌릴 때는 줄여야 빨리 끝난다
WORD_TOLERANCE_S = 0.08  # 정렬 헤드의 한 칸


def korean_samples():
    path = OFFICIAL_TESTS / "samples.json"
    if not path.exists():
        return []
    return [sample for sample in json.loads(path.read_text())["samples"] if sample["language"] == "ko"]


@pytest.mark.parametrize("style", ["verbatim", "clean"])
@pytest.mark.parametrize("precision", ["F16", "Q8_0"])
def test_matches_the_official_transcripts(precision, style):
    model = MODELS / f"gguf/cohere-transcribe-2.0-{precision}.gguf"
    samples = korean_samples()
    if not (CLI.exists() and model.exists() and samples):
        pytest.skip("mg-asr 나 모델이 없다")
    if precision == "F16" and BACKEND == "cpu":
        pytest.skip("F16 을 CPU 로 돌리면 F32 로 올려 약 13 GB 를 쓴다")
    paths = [str(OFFICIAL_TESTS / sample["audio"]) for sample in samples]
    done = subprocess.run(
        [str(CLI), "--model", str(model), "--backend", BACKEND, "--threads", THREADS, "--style", style, *paths],
        check=True,
        capture_output=True,
        text=True,
    )
    results = [json.loads(line) for line in done.stdout.splitlines()]
    assert len(results) == len(samples) > 0
    for sample, result in zip(samples, results, strict=True):
        expected = sample["outputs"][style]
        assert result["text"] == expected["transcript"]
        assert result["engine"]["backend"] == BACKEND
        assert [word[0] for word in result["words"]] == [word[0] for word in expected["words"]]
        for (_, start, end), (_, want_start, want_end) in zip(result["words"], expected["words"], strict=True):
            assert abs(start / 1000 - want_start) <= WORD_TOLERANCE_S
            assert abs(end / 1000 - want_end) <= WORD_TOLERANCE_S
