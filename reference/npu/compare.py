#!/usr/bin/env python3
"""NPU 가 낸 텐서를 공식 encoder(FP32)의 같은 자리와 견준다.

  uv run --project reference/npu reference/npu/compare.py <입력 폴더> <출력 폴더> [조각 이름 ...]

출력 폴더의 <조각>/<block8 | encoded | ...>.f16 를 읽는다. 상대 오차는 오차의 제곱 평균을 공식 값의 제곱 평균으로 나눈 것의 제곱근이다.
"""

from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
import torch

from official import best_device, load_model


def official_states(encoder, folder: Path) -> tuple[dict[str, np.ndarray], int]:
    mel = np.fromfile(folder / "mel.f16", np.float16).reshape(-1, 128)
    steps = int(np.fromfile(folder / "mask.f16", np.float16).sum())
    used = mel[: steps * 8]
    # 채운 자리의 mel 은 정확히 0 이고, 말이 있는 프레임이 통째로 0 일 수는 없다
    used = used[: np.flatnonzero(np.abs(used).sum(-1)).max() + 1]
    features = torch.from_numpy(used.astype(np.float32))[None].to(encoder.device)
    mask = torch.ones(features.shape[:2], dtype=torch.long, device=encoder.device)
    with torch.no_grad():
        out = encoder(features, attention_mask=mask, output_hidden_states=True)
    states = {f"block{i}": state[0].cpu().numpy() for i, state in enumerate(out.hidden_states[1:])}
    return states | {"encoded": out.last_hidden_state[0].cpu().numpy()}, steps


def main() -> None:
    inputs, outputs = Path(sys.argv[1]), Path(sys.argv[2])
    names = sys.argv[3:] or sorted(path.name for path in outputs.iterdir() if path.is_dir())
    encoder = load_model(best_device()).model.encoder
    for name in names:
        want, steps = official_states(encoder, inputs / name)
        for path in sorted((outputs / name).glob("*.f16")):
            got = np.fromfile(path, np.float16).reshape(-1, encoder.config.hidden_size)[:steps].astype(np.float64)
            reference = want[path.stem][:steps].astype(np.float64)
            relative = np.sqrt(((got - reference) ** 2).mean() / (reference**2).mean())
            broken = np.count_nonzero(~np.isfinite(got))
            print(
                f"{name} {path.stem}: 상대 오차 {relative:.5f}, 최대 오차 {np.abs(got - reference).max():.4g} "
                f"(공식 최댓값 {np.abs(reference).max():.4g}), Inf/NaN {broken}, {steps} 걸음"
            )


if __name__ == "__main__":
    main()
