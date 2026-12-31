"""FLEURS 발화마다 화자 임베딩(TitaNet-L)을 뽑는다. 화자를 가르는 규칙은 fleurs_speakers.py 에 있다.

화자 분리 시험에 쓰는 Nemotron 과 다른 모델이다. 발화 전체와 앞 절반, 뒤 절반을 따로 뽑는다.
같은 발화의 두 절반은 틀림없이 같은 사람이므로 문턱값을 확인하는 데 쓴다.

    $MALGYEOL/third_party/venv-diar/bin/python bench/align/embed_fleurs_speakers.py \
        --model titanet.nemo --audio fleurs-ko_kr/audio/test --out test.npz
"""

import argparse
import logging
import sys
from pathlib import Path

import numpy as np
import soundfile as sf
import torch

BATCH = 8
PAD_TO = 2 * 16000  # 길이의 가짓수를 줄여 MPS 가 계산 그래프를 다시 만들지 않게 한다


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--audio", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--device", default="mps" if torch.backends.mps.is_available() else "cpu")
    args = parser.parse_args()

    from nemo.collections.asr.models import EncDecSpeakerLabelModel
    from nemo.utils import logging as nemo_logging

    nemo_logging.setLevel(logging.ERROR)
    model = EncDecSpeakerLabelModel.restore_from(args.model, map_location="cpu").eval().to(args.device)

    def embed(signals):
        """길이가 비슷한 것끼리 묶어 한 번에 넣는다. 채운 자리는 모델이 길이를 보고 뺀다."""
        out = np.zeros((len(signals), 192), dtype=np.float32)
        order = sorted(range(len(signals)), key=lambda i: len(signals[i]))
        for at in range(0, len(order), BATCH):
            chosen = order[at : at + BATCH]
            lengths = [len(signals[i]) for i in chosen]
            padded = np.zeros((len(chosen), -(-max(lengths) // PAD_TO) * PAD_TO), dtype=np.float32)
            for row, i in enumerate(chosen):
                padded[row, : lengths[row]] = signals[i]
            with torch.no_grad():
                _, vectors = model.forward(input_signal=torch.tensor(padded, device=args.device),
                                           input_signal_length=torch.tensor(lengths, device=args.device))
            out[chosen] = torch.nn.functional.normalize(vectors, dim=1).cpu().numpy()
            print(f"{at + len(chosen)}/{len(order)}", file=sys.stderr, flush=True)
        return out

    paths = sorted(args.audio.glob("*.wav"))
    signals = []
    for path in paths:
        samples, rate = sf.read(path, dtype="float32")
        assert rate == 16000 and samples.ndim == 1, path
        signals.append(samples)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    np.savez(args.out, names=np.array([p.name for p in paths]), whole=embed(signals),
             first=embed([s[: len(s) // 2] for s in signals]), second=embed([s[len(s) // 2 :] for s in signals]))
    print(f"{args.out}: {len(paths)} 발화")


if __name__ == "__main__":
    main()
