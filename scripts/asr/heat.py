#!/usr/bin/env python3
"""기기에서 돈 전사가 뜨거워지며 얼마나 느려지는지 본다.

  python3 scripts/asr/heat.py <run_on_device.py 의 결과 폴더> [--every 120]

mg-asr --pieces 가 조각마다 남긴 시각과 samples.tsv 가 같은 시계라 둘을 맞춘다. 기본은 조각마다 한 줄이고,
--every 를 주면 그 초마다 끝난 조각을 묶는다. 온도와 사용률은 조각이 도는 동안의 평균, Thermal Status 는 최고값이다.
"""

from __future__ import annotations

import argparse
import json
from itertools import groupby
from pathlib import Path
from statistics import mean
from typing import NamedTuple

from samples import Sample, read_samples

SAMPLE_RATE = 16000


class Piece(NamedTuple):
    begin: float
    end: float
    audio: float


def read_pieces(folder: Path) -> list[Piece]:
    """안전선에 걸려 멈춘 파일의 조각도 센다."""
    pieces = []
    for name in ("stopped.jsonl", "out.jsonl"):
        path = folder / name
        for line in path.read_text().splitlines() if path.exists() else []:
            record = json.loads(line)
            begin = record["started_s"]
            for piece in record["pieces"]:
                audio = (piece["end_sample"] - piece["begin_sample"]) / SAMPLE_RATE
                pieces.append(Piece(begin, piece["finished_s"], audio))
                begin = piece["finished_s"]
    return sorted(pieces)


def during(samples: list[Sample], pieces: list[Piece]) -> list[Sample]:
    """그 조각들이 도는 동안의 표본. 표본 간격보다 짧으면 가장 가까운 하나."""
    inside = [s for s in samples if any(p.begin <= s.uptime <= p.end for p in pieces)]
    return inside or [min(samples, key=lambda s: abs(s.uptime - pieces[0].end))]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--every", type=float, default=0, metavar="초")
    args = parser.parse_args()

    samples, pieces = read_samples(args.folder / "samples.tsv"), read_pieces(args.folder)
    origin = pieces[0].begin
    numbered = enumerate(pieces)
    groups = groupby(numbered, lambda pair: (pair[1].end - origin) // args.every if args.every else pair[0])
    print("| 지난 시간 | 조각 | 음성 | 걸린 시간 | 배속 | GPU 사용률 | GPU 온도 | 표면 온도 | Thermal Status |")
    print("|---|---|---|---|---|---|---|---|---|")
    for _, group in groups:
        done = [piece for _, piece in group]
        audio, took = sum(p.audio for p in done), sum(p.end - p.begin for p in done)
        near = during(samples, done)
        skin = [s.skin_celsius for s in near if s.skin_celsius is not None]
        print(
            f"| {done[-1].end - origin:.0f}초 | {len(done)} | {audio:.1f}초 | {took:.1f}초 | {audio / took:.2f}배 "
            f"| {mean(s.gpu_busy for s in near):.0f}% | {mean(s.gpu_celsius for s in near):.1f}도 "
            f"| {f'{mean(skin):.1f}도' if skin else '안 잼'} | {max(s.thermal_status for s in near):.0f} |"
        )


if __name__ == "__main__":
    main()
