"""평가할 녹음 하나에 필요한 것을 모은다: 정답 단어, 정답 화자 구간, 두 엔진의 결과."""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np

from words import Word, load_ami_words, load_asr

FRAMES_PER_SECOND = 100
SPEAKERS = 8


@dataclass(frozen=True)
class Recording:
    name: str
    reference: list[Word]
    segments: list[tuple[float, float, str]]  # 정답 화자 구간 (시작, 끝, 화자)
    heard: list[Word]  # 전사 엔진의 단어. 화자는 아직 없다
    probs: np.ndarray  # 화자 분리 엔진의 확률. 프레임 x 화자


def load_rttm(path: Path) -> list[tuple[float, float, str]]:
    rows = [line.split() for line in Path(path).read_text().splitlines() if line.startswith("SPEAKER")]
    return [(float(r[3]), float(r[3]) + float(r[4]), r[7]) for r in rows]


def load_probs(path: Path) -> np.ndarray:
    return np.fromfile(path, dtype=np.float32).reshape(-1, SPEAKERS)


def load_ami(home: Path, split: str, meeting: str, probs: Path) -> Recording:
    ami = home / "datasets/ami"
    return Recording(
        meeting,
        load_ami_words(ami / "manual-1.6.2/words", meeting),
        load_rttm(ami / ("rttm" if split == "test" else "rttm-dev") / f"{meeting}.rttm"),
        load_asr(home / f"datasets/align/ami-{split}/asr/{meeting}.Mix-Headset.json"),
        load_probs(probs / f"{meeting}.Mix-Headset.f32"),
    )


def load_dialog(folder: Path, name: str) -> Recording:
    """fleurs_dialogs 로 합성한 대화. 정답 토막은 한 사람이 이어 말한 글 하나를 단어 하나로 둔다."""
    turns = json.loads((folder / "audio" / f"{name}.json").read_text())["turns"]
    return Recording(
        name,
        [Word(t["text"], t["start"], t["end"], t["speaker"]) for t in turns],
        [(t["start"], t["end"], t["speaker"]) for t in turns],
        load_asr(folder / "asr" / f"{name}.json"),
        load_probs(folder / "diar" / f"{name}.f32"),
    )


def oracle_probs(segments: list[tuple[float, float, str]], frames: int) -> np.ndarray:
    """정답 화자 구간을 화자 분리가 완벽했을 때의 확률(0 또는 1)로 바꾼다."""
    speakers = sorted({s for _, _, s in segments})
    out = np.zeros((frames, SPEAKERS), dtype=np.float32)
    for start, end, speaker in segments:
        out[round(start * FRAMES_PER_SECOND) : round(end * FRAMES_PER_SECOND), speakers.index(speaker)] = 1
    return out
