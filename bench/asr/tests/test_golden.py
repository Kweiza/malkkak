"""공식 저장소에 든 한국어 기대 결과(tests/samples.json)와 네이티브 엔진을 견준다.

모델 파일이나 빌드한 mg-asr 가 없으면 건너뛴다. 기대 단어 시각은 공식이 CPU FP32 로
낸 것이라 양자화 모델에는 여유를 둔다.
"""

import json

import pytest
from native_cli import BACKEND, MODELS, transcribe

OFFICIAL_TESTS = MODELS / "official/tests"
WORD_TOLERANCE_S = 0.08  # 정렬 헤드의 한 칸


def korean_samples():
    path = OFFICIAL_TESTS / "samples.json"
    if not path.exists():
        return []
    return [sample for sample in json.loads(path.read_text())["samples"] if sample["language"] == "ko"]


@pytest.mark.parametrize("style", ["verbatim", "clean"])
@pytest.mark.parametrize("precision", ["F16", "Q8_0"])
def test_matches_the_official_transcripts(precision, style):
    samples = korean_samples()
    paths = [OFFICIAL_TESTS / sample["audio"] for sample in samples]
    results = transcribe(precision, "--style", style, audio=paths)
    for sample, result in zip(samples, results, strict=True):
        expected = sample["outputs"][style]
        assert result["text"] == expected["transcript"]
        assert result["engine"]["backend"] == BACKEND
        assert [word[0] for word in result["words"]] == [word[0] for word in expected["words"]]
        for (_, start, end), (_, want_start, want_end) in zip(result["words"], expected["words"], strict=True):
            assert abs(start / 1000 - want_start) <= WORD_TOLERANCE_S
            assert abs(end / 1000 - want_end) <= WORD_TOLERANCE_S
