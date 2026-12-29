"""전사 평가(bench/asr)의 정규화와 FLEURS 읽기를 그대로 쓴다. 두 보고서의 CER 이 같은 규칙이어야 하기 때문이다."""

import sys
from pathlib import Path

sys.path.append(str(Path(__file__).resolve().parents[1] / "asr"))

from metrics import NORMALIZED, Counts, cer_counts, count_edits, normalize  # noqa: E402
from runs import FLEURS, HOME, Utterance, fleurs_audio, load_fleurs, load_run  # noqa: E402

__all__ = [
    "FLEURS", "HOME", "NORMALIZED", "Counts", "Utterance", "cer_counts", "count_edits", "fleurs_audio", "load_fleurs",
    "load_run", "normalize",
]
