#!/usr/bin/env python3
"""공식 NeMo 추론(FP32, CPU)으로 10 ms 화자 확률을 뽑아 기준값으로 저장한다.

  run_nemo.py --out DIR [--preset offline] [--mel] a.wav b.wav ...

파일마다 <이름>.npy (T, 8) float32 와, --mel 이면 <이름>.mel.npy (T, 128) 를 쓴다.
"""
import argparse
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import numpy as np
import soundfile as sf
import torch
from presets import PRESETS, apply_to_nemo

DEFAULT_NEMO = os.path.expanduser(
    "~/Developments/malgyeol/models/nemotron-3-diarization/Nemotron-3-Diarization.nemo"
)


def load_model(path, preset):
    import nemo
    from nemo.collections.asr.models import SortformerEncLabelModel
    from nemo.utils import logging as nemo_logging

    nemo_logging.setLevel(nemo_logging.ERROR)
    model = SortformerEncLabelModel.restore_from(path, map_location="cpu", strict=False)
    model.eval()
    dtypes = {str(p.dtype) for p in model.parameters()}
    if dtypes != {"torch.float32"}:
        raise SystemExit(f"FP32 가 아니다: {dtypes}")
    apply_to_nemo(model, preset)
    return model, nemo.__version__


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--nemo", default=DEFAULT_NEMO)
    ap.add_argument("--preset", default="offline", choices=sorted(PRESETS))
    ap.add_argument("--out", required=True)
    ap.add_argument("--mel", action="store_true")
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("wavs", nargs="+")
    args = ap.parse_args()

    torch.set_num_threads(args.threads)
    os.makedirs(args.out, exist_ok=True)
    model, nemo_version = load_model(args.nemo, args.preset)
    for wav in args.wavs:
        name = os.path.splitext(os.path.basename(wav))[0]
        pcm, rate = sf.read(wav, dtype="float32", always_2d=False)
        if rate != 16000 or pcm.ndim != 1:
            raise SystemExit(f"{wav}: 16 kHz mono 가 아니다 ({rate} Hz, {pcm.shape})")
        signal = torch.from_numpy(pcm)[None]
        length = torch.tensor([len(pcm)])
        started = time.perf_counter()
        with torch.inference_mode():
            probs = model(audio_signal=signal, audio_signal_length=length)[0].numpy()
        elapsed = time.perf_counter() - started
        np.save(os.path.join(args.out, name + ".npy"), probs)
        if args.mel:
            with torch.inference_mode():
                mel, n = model.process_signal(signal, length)
            np.save(os.path.join(args.out, name + ".mel.npy"), mel[0, :, : int(n[0])].T.numpy())
        meta = {
            "file": name,
            "preset": args.preset,
            "frames": int(probs.shape[0]),
            "audio_seconds": len(pcm) / rate,
            "seconds": round(elapsed, 3),
            "nemo": nemo_version,
            "torch": torch.__version__,
            "device": "cpu",
            "dtype": "float32",
        }
        with open(os.path.join(args.out, name + ".json"), "w") as f:
            json.dump(meta, f, ensure_ascii=False)
        print(json.dumps(meta, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
