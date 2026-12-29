#!/usr/bin/env python3
"""speaker cache 를 줄일 때 고르는 프레임이 FP32 오차만으로 바뀔 만큼 아슬아슬한지 공식 NeMo 로 잰다.

  near_ties.py --steps 14 a.wav

공식과 네이티브의 확률이 녹음 도중에 벌어지면, 벌어지기 바로 앞 압축이 그런 자리인지 본다.
압축마다 확률의 logit 을 정규분포로 조금 흔들어 다시 고르고, 남는 프레임이 달라진 횟수를 센다.
"""
import argparse
import os
import sys
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import soundfile as sf
import torch
from presets import PRESETS
from run_nemo import DEFAULT_NEMO, load_model


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--steps", type=int, required=True, help="앞에서부터 돌릴 조각 수(하나에 27.2 초)")
    ap.add_argument("--noise", type=float, default=1e-5, help="logit 에 더하는 오차의 표준편차")
    ap.add_argument("--trials", type=int, default=50)
    ap.add_argument("wav")
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    torch.manual_seed(0)
    model, _ = load_model(DEFAULT_NEMO, "offline")
    m = model.sortformer_modules
    compress = m._compress_spkcache

    def kept(emb_seq, preds, **rest):
        # 같은 프레임 두 벌 가운데 어느 쪽을 골랐는지는 결과에 차이가 없으므로 내용으로 센다.
        return Counter(row.numpy().tobytes() for row in compress(emb_seq, preds, **rest)[0][0])

    changed = []

    def on_compress(emb_seq, preds, **rest):
        base = kept(emb_seq, preds, **rest)
        logit = torch.logit(preds.double())
        noisy = (torch.sigmoid(logit + args.noise * torch.randn_like(logit)).float()
                 for _ in range(args.trials))
        changed.append(sum(kept(emb_seq, p, **rest) != base for p in noisy))
        print(f"압축 {len(changed)}: {args.trials} 번 가운데 {changed[-1]} 번 바뀜", flush=True)
        return compress(emb_seq, preds, **rest)

    m._compress_spkcache = on_compress
    _, _, chunk, right, _ = PRESETS["offline"]
    pcm, _ = sf.read(args.wav, dtype="float32", frames=(args.steps * chunk + right) * 1280)
    with torch.inference_mode():
        model(audio_signal=torch.from_numpy(pcm)[None], audio_signal_length=torch.tensor([len(pcm)]))


if __name__ == "__main__":
    main()
