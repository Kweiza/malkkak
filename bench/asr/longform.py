#!/usr/bin/env python3
"""긴 음성의 경계 누락 · 중복, 시각 밀림, 무음 헛말을 잰다.

  uv run --project bench/asr python bench/asr/longform.py F16=짧은전사.jsonl,긴전사.jsonl [Q8=...]

같은 엔진과 정밀도로 같은 발화를 하나씩 돌린 결과(짧은전사)를 이어 붙인 것이 비교 기준이다.
그래서 여기 나오는 차이는 모델이 원래 틀리는 몫과 엔진끼리의 차이를 뺀, 나누고 잇는
과정에서 생긴 것이다. 짧은 발화는 각각 35초 이하라 나뉘지 않는다.

조각 경계는 네이티브 결과(mg-asr --pieces)의 begin_sample 에서 읽는다. 공식 추론은 경계를
내지 않으므로 경계 칸이 비어 있다.
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

import numpy as np
from rapidfuzz.distance import Levenshtein

from metrics import NORMALIZED, SPACED, cer_counts, count_edits, normalize
from runs import HOME, Transcript, Word, load_run
from score import percent, table

RATE = 16000
NEAR_CUT_MS = 2000
AUDIO = HOME / "datasets/asr-longform"


def expected_words(segments: list[dict], short: dict[str, Transcript]) -> list[Word]:
    """발화마다 따로 돌린 단어를 긴 파일의 시간축으로 옮긴다."""
    words = []
    for segment in segments:
        shift = (segment["begin_sample"] - segment["skipped_samples"]) * 1000 / RATE
        words += [
            Word(word.text, round(word.start_ms + shift), round(word.end_ms + shift))
            for word in short[segment["file"]].words
        ]
    return words


def bare(word: Word) -> str:
    return normalize(word.text, NORMALIZED)


def compare_words(expected: list[Word], actual: list[Word]) -> tuple[list[tuple[str, int]], np.ndarray]:
    """(갈래, 자리 ms) 목록과, 글이 같은 단어의 (자리, 시작 차이) 배열."""
    left, right = [bare(word) for word in expected], [bare(word) for word in actual]
    changes, drift = [], []
    for op in Levenshtein.opcodes(left, right):
        if op.tag == "equal":
            for i, j in zip(range(op.src_start, op.src_end), range(op.dest_start, op.dest_end), strict=True):
                drift.append((expected[i].start_ms, actual[j].start_ms - expected[i].start_ms))
        elif op.tag == "insert":
            changes += [("더함", actual[j].start_ms) for j in range(op.dest_start, op.dest_end)]
        else:
            tag = "빠짐" if op.tag == "delete" else "바뀜"
            changes += [(tag, expected[i].start_ms) for i in range(op.src_start, op.src_end)]
    return changes, np.array(drift, dtype=float).reshape(-1, 2)


def repeated_runs(text: str) -> int:
    """같은 말 묶음(1~8어절)이 세 번 이상 잇달아 나오는 자리의 수."""
    return len(re.findall(r"(?:^| )((?:\S+ ){0,7}\S+)(?: \1){2,}(?= |$)", normalize(text, SPACED)))


def drift_summary(drift: np.ndarray) -> list[str]:
    offsets = np.abs(drift[:, 1])
    minutes = drift[:, 0] / 60000
    slope = np.polyfit(minutes, drift[:, 1], 1)[0]
    last = drift[minutes > minutes.max() - 2, 1]
    return [
        f"{np.median(drift[:, 1]):+.0f} / {np.percentile(offsets, 95):.0f} / {offsets.max():.0f}",
        f"{slope:+.3f}",
        f"{np.median(last):+.0f}",
    ]


def main() -> None:
    named = [argument.split("=", 1) for argument in sys.argv[1:]]
    if not named or any(len(pair) != 2 or pair[1].count(",") != 1 for pair in named):
        sys.exit(__doc__)
    joined_rows, silence_rows = [], []
    for engine, paths in named:
        short, long = (load_run(path) for path in paths.split(","))
        for name, run in long.items():
            label = f"{engine} · {Path(name).stem}"
            layout = (AUDIO / name).with_suffix(".json")
            if not layout.exists():
                silence_rows.append([label, str(len(normalize(run.text, NORMALIZED))), run.text[:40] or "(빈 출력)"])
                continue
            segments = json.loads(layout.read_text())
            changes, drift = compare_words(expected_words(segments, short), run.words)
            cuts = [piece["begin_sample"] * 1000 / RATE for piece in run.record.get("pieces", [])[1:]]
            near = [change for change in changes if any(abs(change[1] - cut) <= NEAR_CUT_MS for cut in cuts)]

            def tally(items: list[tuple[str, int]]) -> str:
                return " / ".join(str(sum(tag == kind for tag, _ in items)) for kind in ("빠짐", "더함", "바뀜"))

            whole = cer_counts("".join(s["text"] + " " for s in segments), run.text)
            alone_text = "".join(short[s["file"]].text + " " for s in segments)
            alone = cer_counts("".join(s["text"] + " " for s in segments), alone_text)
            joined_rows.append(
                [
                    label,
                    str(run.record["piece_count"]),
                    f"{percent(alone.rate())} → {percent(whole.rate())}",
                    percent(count_edits(normalize(alone_text, NORMALIZED), normalize(run.text, NORMALIZED)).rate()),
                    tally(changes),
                    tally(near) if cuts else "",
                    str(repeated_runs(run.text)),
                    *drift_summary(drift),
                ]
            )
    if joined_rows:
        print(
            table(
                [
                    "결과",
                    "조각",
                    "CER: 따로 → 이어서",
                    "따로 돌린 글과의 차이",
                    "어절 빠짐 / 더함 / 바뀜",
                    f"그 가운데 경계 ±{NEAR_CUT_MS // 1000}초",
                    "세 번 이상 되풀이",
                    "시작 시각 차이 중앙 / 95% / 최대 (ms)",
                    "밀림 (ms/분)",
                    "마지막 2분 중앙 (ms)",
                ],
                joined_rows,
            )
        )
    if silence_rows:
        print("\n" + table(["무음 파일", "나온 글자", "출력"], silence_rows))


if __name__ == "__main__":
    main()
