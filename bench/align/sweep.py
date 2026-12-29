#!/usr/bin/env python3
"""배정 값을 하나씩 바꿔 가며 개발 묶음에서 단어의 화자 정확도를 잰다. 시험 묶음은 받지 않는다.

    uv run python sweep.py --seconds 900 switch_cost=0,1,2,3 context_ms=500,1000,2000
"""

from __future__ import annotations

import argparse
import json
from concurrent.futures import ProcessPoolExecutor

import aligner
from asr_bench import HOME
from evaluate import AMI, Tally, cut_to, score_words
from recordings import load_ami, oracle_probs

COLUMNS = ["모든 단어", "겹친 말", "겹치지 않은 말", "짧은 응답", "불확실 비율", "불확실", "확실", "겹침 표시 정밀도", "겹침 표시 재현율"]


def score(job) -> list[list[Tally]]:
    meeting, seconds, trials = job
    recording = cut_to(load_ami(HOME, "dev", meeting, HOME / "datasets/align/ami-dev/diar"), seconds)
    ideal = oracle_probs(recording.segments, len(recording.probs))
    out = []
    for changes in trials:
        config = aligner.default_config(**changes)
        runs = (aligner.attribute(recording.heard, probs, config) for probs in (recording.probs, ideal))
        out.append([Tally(counts=score_words(recording, [w.word for w in run.words], run.words)) for run in runs])
    return out


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("values", nargs="+", metavar="이름=값,값")
    parser.add_argument("--seconds", type=float, default=900)
    parser.add_argument("--set", action="append", default=[], metavar="이름=값", help="모든 줄에 함께 쓰는 값")
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()
    fixed = {name: json.loads(value) for name, value in (item.split("=") for item in args.set)}
    trials = [fixed]
    for item in args.values:
        name, values = item.split("=")
        trials += [fixed | {name: json.loads(value)} for value in values.split(",")]
    with ProcessPoolExecutor(args.jobs) as pool:
        meetings = list(pool.map(score, [(m, args.seconds, trials) for m in AMI["dev"]]))
    print("| 바꾼 값 | 정답 구간: 모든 단어 | " + " | ".join(COLUMNS) + " |\n|---|" + "---:|" * (len(COLUMNS) + 1))
    for i, changes in enumerate(trials):
        real, ideal = (sum((m[i][k] for m in meetings), Tally()) for k in (0, 1))
        label = ", ".join(f"{k}={v}" for k, v in changes.items() if fixed.get(k) != v) or "기준"
        print(f"| {label} | {ideal.percent('모든 단어'):.2f} | " + " | ".join(f"{real.percent(c):.2f}" for c in COLUMNS) + " |")


if __name__ == "__main__":
    main()
