#!/usr/bin/env python3
"""Android 기기에서 WAV 를 처음부터 끝까지 전사하며 시간 · 메모리 · 온도를 잰다. encoder 는 NPU, decoder 는 CPU.

  ADB_SERIAL=<기기> python3 scripts/npu/transcribe_on_device.py <이름> <GGUF> <WAV 목록> <결과 폴더> [-- mg-asr 옵션...]

<이름> 은 build_encoder.sh 가 만든 models/npu/<이름> 이고, 「cpu」 면 NPU 없이 모델의 encoder 를 CPU 에서 돌린다(견줄 때).
<GGUF> 가 「/data/」 로 시작하면 기기에 이미 있는 파일이고, 아니면 보낸다. 앱처럼 하려면 -- --npu-or-cpu 를 준다.
맨 앞에 --dry-run 을 주면 시작하는 여유 메모리의 기준만 말한다.
먼저 scripts/npu/build_android.sh 로 빌드한다. 환경변수와 끊겼을 때의 일은 on_device.py 에 있다.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from on_device import FOLDER, LIBRARIES, NOT_STARTED, Device, Run, contexts, keep_trying, print_conditions, print_samples, push_engine, push_model

# 시작할 때의 여유 메모리. NPU 조각은 하나씩만 올리지만, 모델의 encoder 를 CPU 에서 돌릴 수 있으면 GGUF 전체(2.3 GB)가 올라간다
NEED_MB = {False: 2500, True: 3500}


def parts_of(name: str) -> list[Path]:
    """NPU 에서 돌릴 조각. 「cpu」 면 없다. 조각이 없는 이름으로 조용히 CPU 에서 돌지 않는다."""
    parts = [] if name == "cpu" else contexts(name)
    if name != "cpu" and not parts:
        sys.exit(f"{name} 의 문맥 바이너리가 없다. scripts/npu/build_encoder.sh 로 만든다")
    return parts


def needed_mb(parts: list[Path], options: list[str]) -> int:
    return NEED_MB[not parts or "--npu-or-cpu" in options]


def summarize(out: Path) -> None:
    print_conditions(out)
    rows = [json.loads(line) for line in (out / "out.jsonl").read_text().splitlines()]
    total = {key: sum(row[key] for row in rows) / 1000 for key in ("elapsed_ms", "mel_ms", "encode_ms", "decode_ms")}
    if rows:
        # 이어 하거나 도중에 멈춘 것도 있으므로 실제로 푼 조각의 길이를 더한다
        audio = sum(piece["end_sample"] - piece["begin_sample"] for row in rows for piece in row["pieces"]) / 16000
        encoder = [row["encoder"] for row in rows]
        wall = sum(row["pieces"][-1]["finished_s"] - row["started_s"] for row in rows if row["pieces"])
        if wall > total["elapsed_ms"] * 1.01 + 1:
            print(f"폰이 잠들었다: 벽시계로 {wall:.1f}초, 깨어 있던 {total['elapsed_ms']:.1f}초. 시험 앱(npuprobe.apk)을 설치하고 다시 잰다")
        print(
            f"파일 {len({row['file'] for row in rows})}개, 음성 {audio:.1f}초를 {total['elapsed_ms']:.1f}초에"
            f"({audio / total['elapsed_ms']:.2f}배). mel {total['mel_ms']:.1f}, encoder {total['encode_ms']:.1f}, "
            f"decoder {total['decode_ms']:.1f}, 뜨거워 쉰 시간 {sum(row['rested_s'] for row in rows):.1f}초(NPU 면 encoder 와 decoder 가 겹쳐 돌아 더하면 전체보다 길다)"
        )
        print(
            f"encoder 장치 {sorted({one['device'] for one in encoder})}, 묶음 {sum(one['batches'] for one in encoder)}번, "
            f"NPU 에 놓인 그래프 {sum(one['nodes_accelerator'] for one in encoder)}개, CPU 로 넘어간 연산 {sum(one['nodes_cpu'] for one in encoder)}개, "
            f"상태 {sorted({row['status'] for row in rows})}, 까닭 {[one['error'] for one in encoder if one['error']]}"
        )
    print_samples(out)


def measure(device: Device, args: argparse.Namespace) -> int:
    run = Run(device, args.out)
    if not run.exists:
        parts = parts_of(args.name)
        push_engine(device, args.name, parts)
        model = str(args.model) if str(args.model).startswith("/data/") else push_model.place(device, args.model, FOLDER)
        device.shell(f"mkdir -p {FOLDER}/wav")
        wavs = [Path(line) for line in args.list.read_text().splitlines() if line]
        for wav in wavs:
            device.push(wav, f"{FOLDER}/wav/{wav.name}")
        options = ["--model", model, "--list", f"{run.folder}/items", "--scratch", run.folder, "--rest-file", f"{run.folder}/rest", "--pieces"]
        if parts:
            options += ["--npu", f"{FOLDER}/{args.name}", "--npu-lib", LIBRARIES]
        run.start("mg-asr", [*options, *args.options], "".join(f"{FOLDER}/wav/{wav.name}\n" for wav in wavs), needed_mb(parts, args.options))
    code = run.finish()
    print_conditions(args.out) if code == NOT_STARTED else summarize(args.out)
    return code


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("name")
    parser.add_argument("model", type=Path)
    parser.add_argument("list", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("options", nargs="*", help="-- 뒤에 mg-asr 옵션")
    parser.add_argument("--dry-run", action="store_true", help="기기를 건드리지 않고 시작하는 여유 메모리의 기준만 말한다")
    args = parser.parse_args()
    if "--dry-run" in args.options:
        parser.error("--dry-run 은 맨 앞에 쓴다")
    if args.dry_run:
        print(f"{args.name}: 여유 메모리 {needed_mb(parts_of(args.name), args.options)} MB 이상일 때 시작한다")
        return
    keep_trying(lambda device: measure(device, args))


if __name__ == "__main__":
    main()
