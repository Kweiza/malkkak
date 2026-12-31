#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["meeteval==0.4.3", "numpy==2.4.2", "rapidfuzz==3.14.3", "scipy==1.17.0", "soxr==1.2.0"]
# ///
"""measure_app.py 로 잰 앱의 결과를 정답과 견준다. 규칙은 bench/ 의 채점기와 같다.

  uv run scripts/android/score_app.py <결과 폴더> --text joined-12min.json      이어 붙인 한국어: CER
      [--official <공식>.jsonl]                                                 공식 추론과의 차이도 적는다
  uv run scripts/android/score_app.py <결과 폴더> --ami <AMI 폴더> EN2002c      영어 회의: DER, 화자까지 본 cpWER

--text 는 [{"text": ...}, ...] 차례의 정답 글이다. --official 에서는 --text 와 이름이 같은 WAV 의 줄을 쓴다. AMI 폴더에는 rttm/ 과 manual-1.6.2/words/ 가 있어야 한다.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "bench" / name) for name in ("align", "asr", "diar")]
from attribution_metrics import cp_error, english_tokens, explode  # noqa: E402
from der import load_rttm, score, segments_from_probs  # noqa: E402
from metrics import cer_counts  # noqa: E402
from runs import load_run  # noqa: E402
from verify_pipeline import read_result  # noqa: E402
from words import Word, load_ami_words  # noqa: E402


def score_text(result: dict, truth: Path, official: Path | None) -> None:
    said = " ".join(piece[2].strip() for piece in result["pieces"])
    spoken = " ".join(segment["text"] for segment in json.loads(truth.read_text()))
    counts = cer_counts(spoken, said)
    print(f"CER {counts.rate():.2%} ({counts})")
    if official:
        expected = load_run(official)[f"{truth.stem}.wav"].text
        base, apart = cer_counts(spoken, expected), cer_counts(expected, said)
        print(
            f"공식 CER {base.rate():.2%} ({base}), 차이 {(counts.rate() - base.rate()) * 100:+.2f}%p,"
            f" 공식과 다른 글자 {apart.errors} / {apart.length:,}"
        )


def score_meeting(result: dict, folder: Path, meeting: str) -> None:
    seconds = result["runs"][1][-1] / 16_000
    der = score(load_rttm(folder / f"rttm/{meeting}.rttm"), segments_from_probs(result["probabilities"]), seconds)
    print(f"DER {der.rates()['der']:.3f}%, 화자 정답 {der.ref_speakers}명 결과 {der.hyp_speakers}명")
    truth = explode(load_ami_words(folder / "manual-1.6.2/words", meeting), english_tokens)
    said = explode(
        [
            Word(text, start / 1000, end / 1000, speaker)
            for (text, start, end, _), (speaker, *_) in zip(result["words"], result["speakers"], strict=True)
        ],
        english_tokens,
    )
    print(f"cpWER {cp_error(truth, said)[0].rate:.2f}%")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path)
    truth = parser.add_mutually_exclusive_group(required=True)
    truth.add_argument("--text", type=Path)
    truth.add_argument("--ami", nargs=2, metavar=("폴더", "회의"))
    parser.add_argument("--official", type=Path)
    args = parser.parse_args()
    if args.official and not args.text:
        parser.error("--official 은 --text 와 함께 쓴다")
    result = read_result(args.out / "result.db")
    if args.text:
        score_text(result, args.text, args.official)
    else:
        score_meeting(result, Path(args.ami[0]), args.ami[1])


if __name__ == "__main__":
    main()
