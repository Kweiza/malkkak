#!/usr/bin/env python3
"""공식 모델을 FP32 로 돌리며 모듈 출력의 최대 절댓값을 재 FP16 연산의 여유를 본다.

  uv run --project reference/asr reference/asr/measure_activations.py --list wavs.txt --limit 60

FP16 의 최댓값은 65,504 다. 모듈 사이의 값만 본다. 행렬곱 안의 누산기나 SwiGLU 의
게이트 곱처럼 모듈 안에서 생겼다 사라지는 값은 잡지 못하므로 곱은 따로 잰다.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import torch
from transcribe_official import DEFAULT_MODEL, load_wav
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

FP16_MAX = 65504.0


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    parser.add_argument("--list", required=True)
    parser.add_argument("--limit", type=int, default=60)
    parser.add_argument("--device", default="mps" if torch.backends.mps.is_available() else "cpu")
    args = parser.parse_args()

    processor = AutoProcessor.from_pretrained(DEFAULT_MODEL)
    model = AutoModelForSpeechSeq2Seq.from_pretrained(DEFAULT_MODEL, dtype=torch.float32).to(args.device).eval()
    largest: dict[str, torch.Tensor] = {}

    def record(name: str, value: torch.Tensor) -> None:
        peak = value.detach().abs().max()
        largest[name] = torch.maximum(largest[name], peak) if name in largest else peak

    def output_hook(name: str):
        def hook(_module, _inputs, output):
            if isinstance(output, torch.Tensor) and output.is_floating_point():
                record(name, output)

        return hook

    def product_hook(name: str):
        # SwiGLU: down_proj 의 입력이 act(gate) * up 이다
        return lambda _module, inputs: record(f"{name} (입력, 게이트 곱)", inputs[0])

    for name, module in model.named_modules():
        if not list(module.children()):
            module.register_forward_hook(output_hook(name))
            if name.endswith("down_proj"):
                module.register_forward_pre_hook(product_hook(name))

    paths = [line for line in Path(args.list).read_text().splitlines() if line][: args.limit]
    for path in paths:
        inputs = processor.apply_transcription_request(load_wav(path), language="ko").to(model.device, dtype=model.dtype)
        model.generate(**inputs, return_alignment_logits=True)

    ranked = sorted(((value.item(), name) for name, value in largest.items()), reverse=True)
    print(f"발화 {len(paths)}개, 모듈 {len(ranked)}개. FP16 최댓값의 비율로 큰 것부터")
    for value, name in ranked[:12]:
        print(f"{value:12.1f}  {value / FP16_MAX:7.1%}  {name}")


if __name__ == "__main__":
    main()
