#!/usr/bin/env python3
"""전사 결과 JSONL 에서 속도와 실제 연산 배치를 뽑는다.

  uv run --project bench/asr python bench/asr/speed.py F16=out.jsonl Q8=out2.jsonl

첫 파일에는 셰이더 컴파일 같은 준비가 섞이므로 따로 보인다. 「배」는 음성 길이 / 걸린 시간이다.
"""

from __future__ import annotations

import sys

from runs import Transcript, load_run
from score import table


def speed(transcripts: list[Transcript]) -> str:
    audio = sum(t.record["duration_ms"] for t in transcripts)
    elapsed = sum(t.record["elapsed_ms"] for t in transcripts)
    return f"{audio / elapsed:.2f}배 ({audio / 1000:.0f}초를 {elapsed / 1000:.1f}초)" if elapsed else "-"


def stage(transcripts: list[Transcript], key: str) -> str:
    if key not in transcripts[0].record:
        return "-"
    total = sum(t.record["elapsed_ms"] for t in transcripts)
    return f"{sum(t.record[key] for t in transcripts) / total:.0%}"


def main() -> None:
    named = [argument.split("=", 1) for argument in sys.argv[1:]]
    if not named or any(len(pair) != 2 for pair in named):
        sys.exit(__doc__)
    rows = []
    for name, path in named:
        runs = list(load_run(path).values())
        rest = runs[1:] or runs
        records = [t.record for t in runs]
        placed = "nodes_cpu" in records[0]
        rows.append(
            [
                name,
                str(len(runs)),
                speed(runs[:1]),
                speed(rest),
                " / ".join(stage(rest, key) for key in ("mel_ms", "encode_ms", "decode_ms")),
                f"{sum(r['nodes_accelerator'] for r in records):,} / {sum(r['nodes_cpu'] for r in records):,}" if placed else "-",
                f"{min(r['matmul_accelerator_ratio'] for r in records):.4f}" if placed else "-",
            ]
        )
    header = ["결과", "파일", "첫 파일", "나머지", "mel / encoder / decoder", "연산 노드 가속기 / CPU", "행렬곱의 가속기 몫(최저)"]
    print(table(header, rows))


if __name__ == "__main__":
    main()
