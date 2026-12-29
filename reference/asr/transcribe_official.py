#!/usr/bin/env python3
"""Cohere Transcribe 2.0 공식 추론(transformers)으로 WAV 를 전사해 JSONL 로 쓴다.

모델 카드의 방법 그대로다: processor.apply_transcription_request -> generate ->
decode / align_word_timestamps. 긴 음성은 공식 processor 가 스스로 나눈다.
한 줄의 모양은 native/asr 의 mg-asr 명령줄 도구와 같아서 bench/asr 가 둘을 똑같이 읽는다.

  uv run --project reference/asr reference/asr/transcribe_official.py --out out.jsonl a.wav b.wav
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import sys
import time
from pathlib import Path

import soundfile
import torch
import transformers
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

ROOT = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
DEFAULT_MODEL = ROOT / "models/cohere-transcribe-2.0/official"
SAMPLE_RATE = 16000


def load_wav(path: str):
    audio, rate = soundfile.read(path, dtype="float32", always_2d=True)
    if rate != SAMPLE_RATE:
        raise SystemExit(f"16 kHz 가 아니다: {path} ({rate} Hz)")
    return audio.mean(axis=1)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    parser.add_argument("wav", nargs="*")
    parser.add_argument("--list", help="한 줄에 WAV 경로 하나인 파일")
    parser.add_argument("--model", default=str(DEFAULT_MODEL))
    parser.add_argument("--out", required=True)
    parser.add_argument("--language", default="ko", help="언어 코드 또는 auto")
    parser.add_argument("--style", default="verbatim", choices=["verbatim", "clean"])
    parser.add_argument("--dtype", default="auto", help="auto(체크포인트 그대로), float32, float16")
    parser.add_argument("--device", default="mps" if torch.backends.mps.is_available() else "cpu")
    parser.add_argument("--batch-size", type=int, default=1, help="한 번에 넣는 파일 수")
    parser.add_argument("--no-words", action="store_true")
    args = parser.parse_args()

    paths = list(args.wav)
    if args.list:
        paths += [line for line in Path(args.list).read_text().splitlines() if line]
    language = None if args.language == "auto" else args.language

    processor = AutoProcessor.from_pretrained(args.model)
    model = AutoModelForSpeechSeq2Seq.from_pretrained(args.model, dtype=args.dtype).to(args.device).eval()
    header = {
        "engine": "official",
        "transformers": transformers.__version__,
        "torch": torch.__version__,
        "dtype": str(model.dtype).removeprefix("torch."),
        "device": args.device,
        "machine": platform.machine(),
        "batch_size": args.batch_size,
        "dither": processor.feature_extractor.dither,
    }
    print(json.dumps(header), file=sys.stderr)

    with open(args.out, "w") as out:
        for begin in range(0, len(paths), args.batch_size):
            batch = paths[begin : begin + args.batch_size]
            audio = [load_wav(path) for path in batch]
            started = time.perf_counter()
            inputs = processor.apply_transcription_request(
                audio, language=language, transcript_mode=args.style
            ).to(model.device, dtype=model.dtype)
            index = inputs["audio_chunk_index"]
            if args.no_words:
                sequences = model.generate(**inputs)
                texts = processor.decode(sequences, skip_special_tokens=True, audio_chunk_index=index)
                rows = [{"text": text} for text in texts]
            else:
                outputs = model.generate(**inputs, return_alignment_logits=True)
                transcripts = processor.decode(outputs.sequences, skip_special_tokens=True)
                rows = processor.align_word_timestamps(
                    transcripts,
                    outputs.alignment_logits,
                    inputs["attention_mask"],
                    language=language,
                    audio_chunk_index=index,
                )
            elapsed = time.perf_counter() - started
            pieces = [sum(1 for sample, _ in index if sample == i) for i in range(len(batch))]
            for path, samples, row, count in zip(batch, audio, rows, pieces, strict=True):
                record = {
                    "file": path,
                    "status": "ok",
                    "duration_ms": round(len(samples) * 1000 / SAMPLE_RATE),
                    "text": row["text"],
                    "words": [
                        [word["text"], round(word["timestamp"][0] * 1000), round(word["timestamp"][1] * 1000)]
                        for word in row.get("chunks", [])
                    ],
                    "unaligned_words": len(row.get("unaligned_words", [])),
                    "piece_count": count,
                    "elapsed_ms": round(elapsed * 1000 / len(batch)),
                    "engine": header,
                }
                out.write(json.dumps(record, ensure_ascii=False) + "\n")
            out.flush()
            print(f"{min(begin + args.batch_size, len(paths))}/{len(paths)}", end="\r", file=sys.stderr)
    print(file=sys.stderr)


if __name__ == "__main__":
    main()
