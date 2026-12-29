#!/usr/bin/env python3
"""FLEURS Korean 으로 여러 전사 결과를 같은 규칙으로 견준다.

  uv run --project bench/asr python bench/asr/score.py \\
      공식=official-bf16.jsonl FP16=native-f16-metal.jsonl Q8=native-q8-metal.jsonl

첫 결과가 기준이다. 모든 결과에 있는 발화만 쓰고 그 수를 밝힌다.
"""

from __future__ import annotations

import sys

import numpy as np

from metrics import (
    CONDITIONS,
    NORMALIZED,
    Counts,
    cer_counts,
    latin_recall,
    number_recall,
    wer_counts,
)
from runs import Transcript, load_fleurs, load_run

ALLOWED_CER_INCREASE = 0.002  # SPEC 14.6: 공식 대비 0.2%p
BOOTSTRAP_ROUNDS = 10000


def table(header: list[str], rows: list[list[str]]) -> str:
    lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    return "\n".join(lines + ["| " + " | ".join(row) + " |" for row in rows])


def percent(value: float) -> str:
    return f"{value * 100:.2f}%"


def cer_difference(base: list[Counts], other: list[Counts]) -> tuple[float, float, float]:
    """CER 차이와 발화 단위 짝지은 부트스트랩 95% 구간."""
    length = np.array([counts.length for counts in base])
    return paired_difference(np.array([b.errors - a.errors for a, b in zip(base, other, strict=True)]), length)


def paired_difference(delta: np.ndarray, length: np.ndarray) -> tuple[float, float, float]:
    """묶음마다 늘어난 오류 수와 정답 길이에서, 오류율의 차이와 묶음을 다시 뽑은 95% 구간."""
    picks = np.random.default_rng(0).integers(0, len(delta), size=(BOOTSTRAP_ROUNDS, len(delta)))
    samples = delta[picks].sum(axis=1) / length[picks].sum(axis=1)
    low, high = np.percentile(samples, [2.5, 97.5])
    return delta.sum() / length.sum(), float(low), float(high)


def timestamp_differences(base: Transcript, other: Transcript) -> list[int]:
    """시작 · 끝 시각의 차이(ms). 어절까지 같을 때만 재고, 아니면 빈 목록이다."""
    if [word.text for word in base.words] != [word.text for word in other.words]:
        return []
    return [
        abs(difference)
        for a, b in zip(base.words, other.words, strict=True)
        for difference in (a.start_ms - b.start_ms, a.end_ms - b.end_ms)
    ]


def timestamp_cells(gaps: list[int]) -> list[str]:
    if not gaps:  # 단어 시각 없이 돌린 결과(transcribe_official.py --no-words)
        return ["안 잼", "안 잼"]
    flat = np.array(gaps)
    p95, p99 = np.percentile(flat, [95, 99])
    return [f"{np.mean(flat == 0):.1%}", f"{np.mean(flat):.1f} / {p95:.0f} / {p99:.0f} / {flat.max()}"]


def main() -> None:
    named = [argument.split("=", 1) for argument in sys.argv[1:]]
    if not named or any(len(pair) != 2 for pair in named):
        sys.exit(__doc__)
    runs = {name: load_run(path) for name, path in named}
    utterances = [u for u in load_fleurs() if all(u.file in run for run in runs.values())]
    minutes = sum(u.samples for u in utterances) / 16000 / 60
    print(f"발화 {len(utterances)}개, {minutes:.1f}분\n")

    names = list(runs)
    rows = []
    for condition in CONDITIONS:
        cells = [f"CER, {condition.name}"]
        for run in runs.values():
            cells.append(percent(sum((cer_counts(u.text, run[u.file].text, condition) for u in utterances), Counts()).rate()))
        rows.append(cells)
        if condition.spaces:
            cells = [f"WER, {condition.name}"]
            for run in runs.values():
                counts = sum((wer_counts(u.text, run[u.file].text, condition) for u in utterances), Counts())
                cells.append(percent(counts.rate()))
            rows.append(cells)

    counts = {name: [cer_counts(u.text, run[u.file].text) for u in utterances] for name, run in runs.items()}
    totals = {name: sum(values, Counts()) for name, values in counts.items()}
    for label, field in (("바뀜", "substitutions"), ("빠짐", "deletions"), ("더함", "insertions")):
        rows.append([f"{label}, {NORMALIZED.name}"] + [percent(getattr(t, field) / t.length) for t in totals.values()])
    for label, recall in (("숫자 맞음", number_recall), ("로마자 낱말 맞음", latin_recall)):
        cells = [label]
        for run in runs.values():
            pairs = [recall(u.text, run[u.file].text) for u in utterances]
            right, total = (sum(column) for column in zip(*pairs, strict=True))
            cells.append(f"{right}/{total}")
        rows.append(cells)
    print(table(["지표", *names], rows))

    base = names[0]
    print(f"\n기준: {base}. CER 는 「{NORMALIZED.name}」, 정답 {totals[base].length:,}글자\n")
    rows = []
    for name in names[1:]:
        difference, low, high = cer_difference(counts[base], counts[name])
        same = sum(runs[base][u.file].text == runs[name][u.file].text for u in utterances)
        gaps = [gap for u in utterances for gap in timestamp_differences(runs[base][u.file], runs[name][u.file])]
        rows.append(
            [
                name,
                f"{difference * 100:+.3f}%p ({low * 100:+.3f} ~ {high * 100:+.3f})",
                "통과" if difference <= ALLOWED_CER_INCREASE else "실패",
                f"{same}/{len(utterances)}",
                *timestamp_cells(gaps),
            ]
        )
    header = ["결과", "CER 차이(95% 구간)", "0.2%p 이내", "글이 똑같은 발화", "시각이 똑같은 경계"]
    print(table([*header, "시각 차이 평균 / 95% / 99% / 최대 (ms)"], rows))


if __name__ == "__main__":
    main()
