#!/usr/bin/env python3
"""공식 encoder(FP32)의 출력을 NPU 출력과 같은 모양의 파일로 쓴다. 견주는 도구가 스스로 맞는지 볼 때 쓴다.

  uv run --project reference/npu reference/npu/record_official.py <입력 폴더> <출력 폴더> <조각 이름> ...
"""

import sys
from pathlib import Path

import numpy as np

from compare import official_states
from official import best_device, load_model

if __name__ == "__main__":
    inputs, outputs, names = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3:]
    encoder = load_model(best_device()).model.encoder
    for name in names:
        states, _ = official_states(encoder, inputs / name)
        (outputs / name).mkdir(parents=True, exist_ok=True)
        for tensor in ("block8", "block24", "encoded"):
            states[tensor].astype(np.float16).tofile(outputs / name / f"{tensor}.f16")
