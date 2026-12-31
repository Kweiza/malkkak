"""리샘플러 시험이 견줄 기준을 soxr 로 만든다.

    uv run --no-project --with soxr==1.2.0 --with numpy==2.4.2 python scripts/audio/make_resampler_reference.py

입력은 6.9 kHz 아래의 소리만 담는다(사인 12개와 대역을 막은 잡음). 두 필터가 서로 다르게 깎는 7.3~8 kHz
를 비워 두어야 통과대역의 이득과 시간축을 -100 dB 까지 견줄 수 있다. 저지대역은 시험이 따로 잰다.

기준은 둘이다. soxr VHQ 는 널리 쓰는 구현이고, exact 는 입력의 푸리에 계수를 새 표본율에서 다시 더한
이론값이다. 44.1 kHz 에서는 soxr 자신이 이론값과 -77.6 dB 만큼 달라서(48 kHz 는 -106.4 dB) 둘 다 둔다.
"""

from pathlib import Path

import numpy as np
import soxr

OUT = Path(__file__).resolve().parents[2] / "core/audio/src/test/resources/resample"
TARGET = 16_000
SECONDS = 0.75


def in_band_signal(rate: int) -> np.ndarray:
    rng = np.random.default_rng(20261229)
    n = int(rate * SECONDS)
    t = np.arange(n) / rate
    tones = sum(
        np.sin(2 * np.pi * f * t + rng.uniform(0, 2 * np.pi)) for f in np.geomspace(90, 6_800, 12)
    )
    spectrum = np.fft.rfft(rng.standard_normal(n))
    spectrum[np.fft.rfftfreq(n, 1 / rate) > 6_900] = 0
    noise = np.fft.irfft(spectrum, n)
    mix = tones / 12 + 0.3 * noise / np.abs(noise).max()
    # 양 끝이 갑자기 잘리면 그 자리에 모든 주파수가 생긴다. 천천히 열고 닫는다.
    fade = np.minimum(1, np.minimum(t, t[::-1]) / 0.02)
    mix = mix * np.sin(fade * np.pi / 2) ** 2
    return np.round(mix / np.abs(mix).max() * 0.8 * 32767).astype("<i2")


def exact(x: np.ndarray, count: int) -> np.ndarray:
    """대역이 막힌 신호의 이론값. 양 끝을 무음으로 닫았으므로 되풀이된다고 보아도 된다."""
    spectrum = np.fft.rfft(x)
    return np.fft.irfft(spectrum[: count // 2 + 1] * (count / len(x)), count)


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for rate in (48_000, 44_100):
        pcm = in_band_signal(rate)
        x = pcm.astype(np.float64) / 32768
        references = {"soxr-vhq": soxr.resample(x, rate, TARGET, quality="VHQ")}
        references["exact"] = exact(x, len(references["soxr-vhq"]))
        pcm.tofile(OUT / f"in-band-{rate}.s16")
        for name, samples in references.items():
            samples.astype("<f4").tofile(OUT / f"in-band-{rate}-{name}.f32")
        gap = references["soxr-vhq"] - references["exact"]
        print(rate, "soxr 와 이론값의 차이 %.1f dB" % (20 * np.log10(gap.std() / references["exact"].std())))


if __name__ == "__main__":
    main()
