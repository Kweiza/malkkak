#!/usr/bin/env python3
"""또 다른 공식 구현(transformers)의 오프라인 경로로 확률을 뽑는다.

NeMo 와 transformers 는 둘 다 공식이다. 둘 사이의 차이를 재면 네이티브 엔진과 NeMo 의 차이가
구현을 바꿀 때 으레 생기는 만큼인지 알 수 있다. 출력 형식은 run_nemo.py 와 같다.
"""
import argparse
import json
import os
import time

import numpy as np
import soundfile as sf
import torch
from transformers import AutoModelForAudioFrameClassification, AutoProcessor

DEFAULT_MODEL = os.path.expanduser("~/Developments/malgyeol/models/nemotron-3-diarization")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=DEFAULT_MODEL)
    ap.add_argument("--out", required=True)
    ap.add_argument("--device", default="cpu")
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("wavs", nargs="+")
    args = ap.parse_args()

    torch.set_num_threads(args.threads)
    os.makedirs(args.out, exist_ok=True)
    processor = AutoProcessor.from_pretrained(args.model)
    model = AutoModelForAudioFrameClassification.from_pretrained(args.model, dtype=torch.float32)
    model = model.to(args.device).eval()
    c = model.config
    geometry = (c.streaming_config.speaker_cache_length, c.fifo_length, c.chunk_length,
                c.chunk_right_context, c.speaker_cache_update_period)
    if geometry != (264, 40, 340, 40, 300):
        raise SystemExit(f"모델 카드의 30.4 초 설정이 아니다: {geometry}")
    for wav in args.wavs:
        name = os.path.splitext(os.path.basename(wav))[0]
        pcm, rate = sf.read(wav, dtype="float32")
        inputs = processor(pcm, sampling_rate=rate).to(args.device)
        started = time.perf_counter()
        with torch.inference_mode():
            probs = model(**inputs).logits.sigmoid()[0].float().cpu().numpy()
        probs = probs[: len(pcm) // 160]
        np.save(os.path.join(args.out, name + ".npy"), probs)
        meta = {"file": name, "frames": len(probs), "audio_seconds": len(pcm) / rate,
                "preset": "offline", "seconds": round(time.perf_counter() - started, 3), "device": args.device,
                "dtype": "float32", "torch": torch.__version__}
        with open(os.path.join(args.out, name + ".json"), "w") as f:
            json.dump(meta, f)
        print(json.dumps(meta), flush=True)


if __name__ == "__main__":
    main()
