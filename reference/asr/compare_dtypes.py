#!/usr/bin/env python3
"""조각 하나(35초 이하 WAV)를 공식 FP32, BF16, FP16 으로 풀어 어느 토큰에서 갈리는지 본다.

한 정밀도만 다른 글을 낼 때, 엔진이 틀린 것인지 점수가 거의 같은 두 토큰이 반올림으로 갈린 것인지
가리는 데 쓴다. 점수 차가 BF16 의 눈금(8~16 사이에서 0.0625)보다 작으면 BF16 은 둘을 가리지 못한다.
전사문은 갈리는 토큰 둘만 나온다. --sha256 은 bench/asr/tests/test_repeat.py 에 적힌 글의 해시다.

  uv run --project reference/asr reference/asr/compare_dtypes.py --language en 조각.wav
"""

from __future__ import annotations

import argparse
import hashlib

import torch
from transcribe_official import DEFAULT_MODEL, load_wav
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

DTYPES = ("float32", "bfloat16", "float16")


def decode(processor, audio, language: str, dtype: str, device: str) -> tuple[list[int], torch.Tensor]:
    """고른 토큰과 단계마다의 점수 [단계, 어휘]."""
    model = AutoModelForSpeechSeq2Seq.from_pretrained(DEFAULT_MODEL, dtype=getattr(torch, dtype)).to(device).eval()
    inputs = processor.apply_transcription_request(audio, language=language).to(device, dtype=model.dtype)
    if len(inputs["audio_chunk_index"]) != 1:
        raise SystemExit("35초보다 길어 여러 조각으로 나뉜다. 한 조각만 잘라 넣는다")
    prompt = inputs["decoder_input_ids"].shape[1]
    output = model.generate(**inputs, return_dict_in_generate=True, output_logits=True)
    return output.sequences[0, prompt:].tolist(), torch.stack(output.logits)[:, 0].float().cpu()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    parser.add_argument("wav")
    parser.add_argument("--language", default="ko")
    parser.add_argument("--device", default="mps" if torch.backends.mps.is_available() else "cpu")
    parser.add_argument("--sha256", action="store_true", help="글의 SHA-256 도 쓴다")
    args = parser.parse_args()

    processor = AutoProcessor.from_pretrained(DEFAULT_MODEL)
    audio = load_wav(args.wav)
    eos = processor.tokenizer.eos_token_id
    runs = {dtype: decode(processor, audio, args.language, dtype, args.device) for dtype in DTYPES}
    base, _ = runs["float32"]

    for dtype, (tokens, _) in runs.items():
        split = next((i for i, (a, b) in enumerate(zip(base, tokens, strict=False)) if a != b), None)
        ended = "스스로 끝남" if tokens[-1] == eos else "출력 한도에 걸림"
        print(f"{dtype:9} 토큰 {len(tokens)}, {ended}, FP32 와 ", end="")
        print("같다" if tokens == base else f"{split} 번째(0부터)에서 갈린다")
        if args.sha256:
            text = processor.decode([tokens], skip_special_tokens=True)[0]
            print(f"{'':9} {hashlib.sha256(text.encode()).hexdigest()}")
        if split is None:
            continue
        for name in ("float32", dtype):
            top = runs[name][1][split].topk(3)
            shown = ", ".join(
                f"{processor.tokenizer.convert_ids_to_tokens(int(token))!r} {score:.4f}"
                for score, token in zip(top.values, top.indices, strict=True)
            )
            print(f"{'':9} {name} 의 점수: {shown}")


if __name__ == "__main__":
    main()
