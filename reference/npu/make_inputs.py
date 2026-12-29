#!/usr/bin/env python3
"""WAV 를 공식 processor 로 전처리해 NPU 그래프의 입력으로 쓴다. 긴 음성은 공식 규칙대로 나뉜다.

  uv run --project reference/npu reference/npu/make_inputs.py <폴더> --list <WAV 목록>
  uv run --project reference/npu reference/npu/make_inputs.py <폴더> a.wav b.wav

<폴더>/<파일 이름>.<조각 번호>/{mel,mask2,mask4,mask}.f16 와 조각 목록 items 를 쓴다.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
import soundfile

from encoder_graph import Shape, pad_inputs
from official import FULL_FRAMES, SAMPLE_RATE, load_processor


def chunks(processor, wav: Path):
    """공식 processor 가 나눈 조각마다 (이름, 쓰는 프레임만 남긴 log-mel)."""
    audio, rate = soundfile.read(wav, dtype="float32", always_2d=True)
    if rate != SAMPLE_RATE:
        raise SystemExit(f"16 kHz 가 아니다: {wav} ({rate} Hz)")
    inputs = processor.apply_transcription_request([audio.mean(axis=1)], language="ko")
    for index, (mel, mask) in enumerate(zip(inputs["input_features"], inputs["attention_mask"], strict=True)):
        yield f"{wav.stem}.{index}", mel[: int(mask.sum())].numpy()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path)
    parser.add_argument("wav", nargs="*", type=Path)
    parser.add_argument("--list", type=Path)
    parser.add_argument("--frames", type=int, default=FULL_FRAMES)
    args = parser.parse_args()
    wavs = args.wav + ([Path(line) for line in args.list.read_text().splitlines() if line] if args.list else [])

    processor = load_processor()
    shape = Shape(args.frames, hidden=1280, heads=8)
    names, longest = [], 0
    for wav in wavs:
        for name, mel in chunks(processor, wav):
            folder = args.out / name
            folder.mkdir(parents=True, exist_ok=True)
            for tensor, value in pad_inputs(mel, shape).items():
                value.astype(np.float16).tofile(folder / f"{tensor}.f16")
            names.append(name)
            longest = max(longest, len(mel))
    (args.out / "items").write_text("".join(f"{name}\n" for name in names))
    print(f"조각 {len(names)}개, 가장 긴 것 {longest} 프레임")


if __name__ == "__main__":
    main()
