#!/usr/bin/env python3
"""NPU 실행이 뜨거워지며 얼마나 느려지는지 본다.

  python3 scripts/npu/heat.py <run_on_device.py 의 결과 폴더> [--every 10]

out.jsonl 의 시각(at_s)과 samples.tsv 가 같은 시계라, 그 초마다 묶어 실행 시간과 온도 · 여유 메모리를 나란히 적는다.
"""

import argparse
import json
from pathlib import Path
from statistics import mean, median


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--every", type=float, default=10, metavar="초")
    args = parser.parse_args()

    events = [json.loads(line) for line in (args.folder / "out.jsonl").read_text().splitlines()]
    samples = [[float(cell or 0) for cell in line.split("\t")] for line in (args.folder / "samples.tsv").read_text().splitlines()]
    begin, end = events[0]["at_s"], events[-1]["at_s"]
    print("| 지난 시간 | 실행 | 실행 가운데값 | 올리기 | 표면 온도 | Thermal Status | 여유 메모리 최저 |")
    print("|---|---|---|---|---|---|---|")
    while begin < end:
        inside = [event for event in events if begin <= event["at_s"] < begin + args.every]
        near = [sample for sample in samples if begin <= sample[0] < begin + args.every]
        runs = [event["ms"] for event in inside if event["event"] == "run"]
        loads = [event["ms"] for event in inside if event["event"] == "load"]
        if near:
            print(
                f"| {begin - events[0]['at_s'] + args.every:.0f}초 | {len(runs)} | {f'{median(runs):.1f} ms' if runs else '-'} "
                f"| {len(loads)}번 {sum(loads):.0f} ms | {mean(s[5] for s in near):.1f}도 | {max(s[4] for s in near):.0f} "
                f"| {min(s[2] for s in near):.0f} MB |"
            )
        begin += args.every


if __name__ == "__main__":
    main()
