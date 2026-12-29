"""measure.sh 가 남긴 samples.tsv 를 읽는다. run_on_device.py 와 heat.py 가 함께 쓴다."""

from __future__ import annotations

from pathlib import Path
from typing import NamedTuple


class Sample(NamedTuple):
    uptime: float  # 기기가 켜진 뒤의 초. mg-asr 가 쓰는 조각 시각과 같은 시계
    rss: float  # MB. GPU 메모리도 여기 들어 있다
    swap: float
    gpu: float
    available: float
    swap_free: float
    gpu_busy: float  # %
    gpu_celsius: float
    thermal_status: float
    skin_celsius: float | None  # 이 칸이 없던 때의 결과면 None


def read_samples(path: Path) -> list[Sample]:
    samples = []
    for line in path.read_text().splitlines():
        cells = line.split("\t")
        *numbers, gpu_millicelsius, status = [float(cell or 0) for cell in cells[:9]]
        skin = float(cells[9]) if len(cells) > 9 and cells[9] else None
        samples.append(Sample(*numbers, gpu_millicelsius / 1000, status, skin))
    return samples
