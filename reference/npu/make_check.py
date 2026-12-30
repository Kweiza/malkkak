#!/usr/bin/env python3
"""앱이 휴대폰의 NPU 를 확인할 때 쓰는 짧은 입력과, 공식 encoder(FP32)가 거기에 낸 답을 만든다.

  uv run --project reference/npu reference/npu/make_check.py [<폴더>]

core/engine/src/main/resources/npu/check.bin 을 쓴다. 폴더를 주면 mg-npu 와 시뮬레이터에 넣을 입력(make_inputs.py 와 같은 꼴)도 쓴다.
소리는 사람의 녹음이 아니다. 성대의 떨림과 입안의 울림을 흉내 낸 모음, 그 사이의 마찰음을 식으로 만든다. 늘 같은 소리가 나온다.
꼴은 native/npu/src/check.cpp 가 읽는다: 머리(<8s5i6f), mel [mel, 프레임], encoded, block8, block24 [걸음, 폭]. 모두 리틀 엔디언 FP16.
"""

from __future__ import annotations

import struct
import sys
from pathlib import Path

import numpy as np
import torch

from encoder_graph import Shape, pad_inputs
from official import FULL_FRAMES, SAMPLE_RATE, load_model, load_processor

OUT = Path(__file__).resolve().parents[2] / "core/engine/src/main/resources/npu/check.bin"
SECONDS = 3.0
# 걸음마다 구한 상대 오차의 (중앙값, 90% 자리) 한도. 정한 까닭은 docs/NPU_DEVICES.md 의 「자기 확인」.
LIMITS = {"encoded": (0.1, 0.5), "block8": (0.02, 0.2), "block24": (0.03, 0.3)}

# 모음마다 입안이 울리는 높이(Hz)
VOWELS = [(730, 1090, 2440), (270, 2290, 3010), (300, 870, 2240), (530, 1840, 2480), (570, 840, 2410)]


def resonate(signal: np.ndarray, frequency: float, width: float) -> np.ndarray:
    radius = np.exp(-np.pi * width / SAMPLE_RATE)
    a1, a2 = 2 * radius * np.cos(2 * np.pi * frequency / SAMPLE_RATE), -(radius**2)
    out, y1, y2 = np.empty_like(signal), 0.0, 0.0
    for i, x in enumerate(signal):
        y1, y2 = (1 - a1 - a2) * x + a1 * y1 + a2 * y2, y1
        out[i] = y1
    return out


def sound() -> np.ndarray:
    noise = np.random.Generator(np.random.PCG64(20261230))
    total = int(SECONDS * SAMPLE_RATE)
    pitch = 120 + 25 * np.sin(2 * np.pi * 0.7 * np.arange(total) / SAMPLE_RATE)
    phase = np.cumsum(pitch / SAMPLE_RATE)
    pulses = np.diff(np.floor(phase), prepend=0.0)
    syllable = total // 12
    out = np.zeros(total)
    for index in range(12):
        begin = index * syllable
        hiss = syllable // 4
        fricative = resonate(noise.standard_normal(hiss), 4200, 900) * np.hanning(hiss)
        voiced = pulses[begin + hiss : begin + syllable] + 0.002 * noise.standard_normal(syllable - hiss)
        for frequency in VOWELS[index % len(VOWELS)]:
            voiced = resonate(voiced, frequency, 60 + frequency / 20)
        out[begin : begin + hiss] += 0.05 * fricative / np.abs(fricative).max()
        out[begin + hiss : begin + syllable] += 0.3 * voiced / np.abs(voiced).max() * np.hanning(syllable - hiss) ** 0.3
    return out.astype(np.float32)


def main() -> None:
    inputs = load_processor().apply_transcription_request([sound()], language="ko")
    mel = inputs["input_features"][0][: int(inputs["attention_mask"][0].sum())].numpy().astype(np.float16)
    encoder = load_model().model.encoder
    with torch.no_grad():
        states = encoder(
            torch.from_numpy(mel.astype(np.float32))[None], attention_mask=torch.ones(1, len(mel), dtype=torch.long), output_hidden_states=True
        )
    # hidden_states[0] 은 첫 블록에 들어가는 것이다
    answers = {"encoded": states.last_hidden_state[0], "block8": states.hidden_states[9][0], "block24": states.hidden_states[25][0]}
    answers = {name: value.numpy().astype(np.float16) for name, value in answers.items()}
    rows, width = answers["encoded"].shape
    head = struct.pack("<8s5i6f", b"MGNPUCK1", mel.shape[1], len(mel), len(mel), rows, width, *(limit for name in answers for limit in LIMITS[name]))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(head + mel.T.tobytes() + b"".join(value.tobytes() for value in answers.values()))
    print(f"{OUT}: {OUT.stat().st_size:,} 바이트, {len(mel)} 프레임, {rows} 걸음")
    if len(sys.argv) > 1:
        folder = Path(sys.argv[1]) / "check"
        folder.mkdir(parents=True, exist_ok=True)
        for name, value in pad_inputs(mel, Shape(FULL_FRAMES, hidden=1280, heads=8)).items():
            value.astype(np.float16).tofile(folder / f"{name}.f16")
        (folder.parent / "items").write_text("check\n")


if __name__ == "__main__":
    main()
