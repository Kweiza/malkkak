#!/usr/bin/env python3
"""긴 음성과 무음 시험 파일을 만든다.

  uv run --project bench/asr python bench/asr/make_longform.py 짧은전사.jsonl [출력 폴더]

joined-12min   FLEURS 발화를 그대로 이어 붙인 12분. 발화 앞뒤의 원래 무음이 남아 있다
joined-60min   같은 방법으로 서로 다른 문장을 모두 이은 것
tight-12min    말 앞뒤를 0.05초만 남기고 잘라 붙인 것. 조용한 자리가 적어 말 한가운데서
               나뉘기 쉽다. 말의 자리는 짧은전사.jsonl(공식 추론)의 단어 시각으로 정한다
silence-*      디지털 무음, 아주 작은 백색 잡음, 방 소음처럼 낮은 소리가 큰 잡음

joined-*, tight-* 옆에는 이어 붙인 자리를 적은 .json 을 둔다.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import soundfile

from runs import HOME, Transcript, Utterance, fleurs_audio, load_fleurs, load_run

RATE = 16000
KEEP_MS = 50


def write_joined(path: Path, parts: list[tuple], minutes: float | None) -> None:
    """parts 는 (발화, 샘플, 원본에서 잘라낸 앞부분 길이)."""
    limit = float("inf") if minutes is None else minutes * 60 * RATE
    chosen, segments, position = [], [], 0
    for utterance, samples, skipped in parts:
        if position >= limit:
            break
        chosen.append(samples)
        segments.append(
            {
                "file": utterance.file,
                "text": utterance.text,
                "begin_sample": position,
                "end_sample": position + len(samples),
                "skipped_samples": skipped,
            }
        )
        position += len(samples)
    soundfile.write(path, np.concatenate(chosen), RATE, subtype="PCM_16")
    path.with_suffix(".json").write_text(json.dumps(segments, ensure_ascii=False, indent=1))
    print(f"{path.name}: 발화 {len(segments)}개, {position / RATE / 60:.1f}분")


def write_silences(out: Path) -> None:
    rng = np.random.default_rng(0)

    def brown(n: int) -> np.ndarray:
        noise = np.cumsum(rng.standard_normal(n))
        noise -= np.convolve(noise, np.ones(RATE) / RATE, mode="same")  # 느린 흔들림을 뺀다
        return noise / np.sqrt(np.mean(noise**2))

    signals = {
        "silence-zero-10s": np.zeros(10 * RATE),
        "silence-zero-60s": np.zeros(60 * RATE),
        "silence-zero-300s": np.zeros(300 * RATE),
        "silence-white-70dB-60s": rng.standard_normal(60 * RATE) * 10 ** (-70 / 20),
        "silence-white-50dB-60s": rng.standard_normal(60 * RATE) * 10 ** (-50 / 20),
        "silence-room-45dB-300s": brown(300 * RATE) * 10 ** (-45 / 20),
    }
    for name, signal in signals.items():
        soundfile.write(out / f"{name}.wav", signal, RATE, subtype="PCM_16")
    print(f"무음 파일 {len(signals)}개")


def one_per_sentence(utterances: list[Utterance]) -> list[Utterance]:
    """같은 문장이 두 번 나오면 되풀이 전사와 구별할 수 없으므로 문장마다 처음 것만 쓴다."""
    sentences = {}
    for utterance in utterances:
        sentences.setdefault(utterance.sentence_id, utterance)
    return list(sentences.values())


def joinable(utterances: list[Utterance], short: dict[str, Transcript], split: str = "test") -> tuple[list, list]:
    """write_joined 에 줄 토막들: 발화를 그대로 둔 것과, 말 앞뒤를 KEEP_MS 만 남기고 자른 것."""
    whole, tight = [], []
    for utterance in one_per_sentence([utterance for utterance in utterances if short[utterance.file].words]):
        samples, rate = soundfile.read(fleurs_audio(utterance, split), dtype="float32")
        assert rate == RATE and samples.ndim == 1
        whole.append((utterance, samples, 0))
        words = short[utterance.file].words
        begin = max(0, words[0].start_ms - KEEP_MS) * RATE // 1000
        end = min(len(samples), (words[-1].end_ms + KEEP_MS) * RATE // 1000)
        tight.append((utterance, samples[begin:end], begin))
    return whole, tight


def main() -> None:
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    short = load_run(sys.argv[1])
    out = Path(sys.argv[2]) if len(sys.argv) == 3 else HOME / "datasets/asr-longform"
    out.mkdir(parents=True, exist_ok=True)

    whole, tight = joinable(load_fleurs(), short)
    write_joined(out / "joined-12min.wav", whole, 12)
    write_joined(out / "joined-60min.wav", whole, None)
    write_joined(out / "tight-12min.wav", tight, 12)
    write_silences(out)


if __name__ == "__main__":
    main()
