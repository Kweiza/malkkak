#!/usr/bin/env python3
"""긴 녹음의 전사를 공식 결과와 견준다. 다른 글자 수와 단어 시각의 차이를 적는다.

  uv run --project bench/asr python reference/npu/score_long.py <공식>.jsonl <이름>=<결과>.jsonl [...]

FLEURS 처럼 정답이 있는 자료는 bench/asr/score.py 로 잰다. 여기서는 정답 대신 공식 추론이 기준이다.
"""

import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parents[2] / "bench/asr"))
from metrics import cer_counts  # noqa: E402
from runs import load_run  # noqa: E402
from score import timestamp_differences  # noqa: E402


def main() -> None:
    if len(sys.argv) < 3 or any("=" not in argument for argument in sys.argv[2:]):
        sys.exit(__doc__)
    official = load_run(sys.argv[1])
    print("| 음성 | 결과 | 다른 글자 / 전체 | 시각이 똑같은 경계 | 시각 차이 최대 |\n|---|---|---|---|---|")
    for name, path in (argument.split("=", 1) for argument in sys.argv[2:]):
        for file, made in load_run(path).items():
            counts = cer_counts(official[file].text, made.text)
            gaps = np.array(timestamp_differences(official[file], made))
            same = f"{np.mean(gaps == 0):.1%} | {gaps.max()} ms" if gaps.size else "어절이 달라 못 잼 | "
            print(f"| {file} | {name} | {counts.errors} / {counts.length:,} | {same} |")


if __name__ == "__main__":
    main()
