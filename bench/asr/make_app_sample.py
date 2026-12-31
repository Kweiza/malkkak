#!/usr/bin/env python3
"""앱 안의 벤치마크가 쓰는 짧은 한국어 소리와 정답을 만든다.

  uv run --project bench/asr python bench/asr/make_app_sample.py [출력 폴더]

FLEURS ko_kr test(CC BY 4.0) 에서 서로 다른 문장을 차례로 골라 40초가 넘을 때까지 이어 붙인다. 결과를 보고 고르지
않는다. 앱의 CER 은 숫자 읽기를 통일하지 않으므로 숫자나 로마자가 든 문장만 뺀다. 소리는 이어 붙이기만 하고
고치지 않는다. 사람이 바뀌는 자리의 정답은 없으므로 화자 분리 정확도(DER)는 이 소리로 재지 못한다.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import numpy as np
import soundfile

from runs import fleurs_audio, load_fleurs

RATE = 16000
SECONDS = 40
OUT = Path(__file__).parents[2] / "core/processing/src/main/res/raw"


def main() -> None:
    out = Path(sys.argv[1]) if len(sys.argv) == 2 else OUT
    chosen, sentences, total = [], set(), 0
    for utterance in load_fleurs():
        if utterance.sentence_id in sentences or re.search(r"[0-9A-Za-z\"()]", utterance.text):
            continue
        sentences.add(utterance.sentence_id)
        chosen.append(utterance)
        total += utterance.samples
        if total >= SECONDS * RATE:
            break
    sounds = []
    for utterance in chosen:
        # 원본은 실수(float) WAV 다. int16 으로 바로 읽으면 배율 없이 잘려 모두 0 이 된다.
        samples, rate = soundfile.read(fleurs_audio(utterance), dtype="float32")
        assert rate == RATE and samples.ndim == 1
        sounds.append(samples)
        print(utterance.file, f"{len(samples) / RATE:.2f}초")
    out.mkdir(parents=True, exist_ok=True)
    soundfile.write(out / "benchmark_speech.wav", np.concatenate(sounds), RATE, subtype="PCM_16")
    (out / "benchmark_reference.txt").write_text("\n".join(utterance.text for utterance in chosen) + "\n")


if __name__ == "__main__":
    main()
