"""녹음하는 동안 미리 전사한 것이 끝난 뒤 한꺼번에 한 것과 같은지 맥에서 확인한다.

자라는 녹음을 흉내 내어 앞부분만 든 WAV 를 엔진에 주고, 확정된 조각만 모은 뒤 마지막에 나머지를 준다.
앱이 쓰는 규칙과 같다. 뒤에 1초 이상 남은 조각만 확정이고, 다음은 확정된 조각의 끝에서 시작한다.
이미 푼 앞부분은 파일에 구멍(0)으로 두어, 엔진이 시작 자리의 앞을 보지 않는다는 것도 함께 확인한다.

    uv run --project bench/asr bench/asr/growing.py --engine native/build/host/asr/mg-asr --model <gguf> \
        --out <폴더> --windows 240 random:1 -- <16kHz 16비트 모노 WAV>...

--windows 는 미리 풀 때 주는 길이다. 초로 적거나 random:<씨앗>(36~300초)으로 적는다.
조각, 글, 단어, 시각, 자주 쓰는 단어로 바꾼 곳, 다시 들어 되찾은 곳이 하나라도 다르면 1 로 끝난다.
"""

from __future__ import annotations

import argparse
import json
import random
import subprocess
import sys
from collections.abc import Iterator
from pathlib import Path

RATE = 16000
HEADER = 44
SAMPLE_BYTES = 2
SETTLED_TAIL = RATE  # core/inference 의 SpeechAudio.settles 와 같다


def data_of(wav: Path) -> tuple[int, int]:
    """소리의 자리와 표본 수."""
    with wav.open("rb") as file:
        riff = file.read(12)
        assert riff[:4] == b"RIFF" and riff[8:] == b"WAVE", wav
        while True:
            name, size = file.read(4), int.from_bytes(file.read(4), "little")
            if name == b"data":
                return file.tell(), size // SAMPLE_BYTES
            if name == b"fmt ":
                body = file.read(size)
                assert body[:4] == b"\1\0\1\0" and int.from_bytes(body[4:8], "little") == RATE and body[14] == 16, wav
            else:
                file.seek(size + size % 2, 1)


def cut(wav: Path, begin: int, end: int, target: Path) -> Path:
    """`wav` 의 앞 `end` 표본만큼 길지만 `begin` 앞은 구멍인 파일."""
    at, _ = data_of(wav)
    size = end * SAMPLE_BYTES
    with wav.open("rb") as source, target.open("wb") as out:
        out.write(b"RIFF" + (size + HEADER - 8).to_bytes(4, "little") + b"WAVEfmt " + (16).to_bytes(4, "little"))
        out.write(b"\1\0\1\0" + RATE.to_bytes(4, "little") + (RATE * SAMPLE_BYTES).to_bytes(4, "little"))
        out.write(b"\2\0\x10\0" + b"data" + size.to_bytes(4, "little"))
        source.seek(at + begin * SAMPLE_BYTES)
        out.seek(HEADER + begin * SAMPLE_BYTES)
        out.write(source.read((end - begin) * SAMPLE_BYTES))
    return target


def windows(kind: str) -> Iterator[int]:
    if not kind.startswith("random:"):
        while True:
            yield int(float(kind) * RATE)
    source = random.Random(int(kind.removeprefix("random:")))
    while True:
        yield source.randrange(36 * RATE, 300 * RATE)


class Engine:
    def __init__(self, options: argparse.Namespace) -> None:
        self.command = [options.engine, "--model", options.model, "--backend", options.backend, "--pieces"]
        self.command += ["--threads", str(options.threads)]
        self.command += ["--language", options.language]
        self.command += ["--words", options.words] if options.words else []
        self.command += ["--rehear"] if options.rehear else []

    def hear(self, wav: Path, begin: int = 0) -> dict:
        ran = subprocess.run([*self.command, "--start-sample", str(begin), str(wav)], capture_output=True, text=True)
        if ran.returncode != 0:
            sys.exit(f"{wav} 를 {begin} 부터 듣지 못했다: {ran.stderr[-500:]}")
        return json.loads(ran.stdout)


def pieces_of(result: dict) -> list[dict]:
    """조각마다 글, 단어와 시각, 바꾼 곳. 어느 실행에서 나왔는지는 남기지 않는다."""
    pieces, first = [], 0
    for piece in result["pieces"]:
        last = first + piece["word_count"]
        kept = {key: value for key, value in piece.items() if key != "finished_s"}
        kept["words"] = result["words"][first:last]
        for name in ("changes", "recovered"):
            kept[name] = [
                {**item, "first_word": item["first_word"] - first}
                for item in result[name]
                if first <= item["first_word"] < last
            ]
        pieces.append(kept)
        first = last
    assert first == len(result["words"])
    for name in ("changes", "recovered"):  # 시각이 없어 단어에 못 붙인 것이 있으면 견주지 못한 채 「같다」고 하지 않는다
        assert sum(len(piece[name]) for piece in pieces) == len(result[name]), f"조각에 붙이지 못한 {name} 가 있다"
    return pieces


def heard_while_growing(engine: Engine, wav: Path, kind: str, scratch: Path) -> tuple[list[dict], int, int]:
    """확정된 조각을 모은 것, 미리 돈 횟수, 버린 조각의 수."""
    _, total = data_of(wav)
    pieces: list[dict] = []
    begin = runs = wasted = 0
    for length in windows(kind):
        end = begin + length
        if end >= total:
            break
        heard = pieces_of(engine.hear(cut(wav, begin, end, scratch), begin))
        settled = [piece for piece in heard if end - piece["end_sample"] >= SETTLED_TAIL]
        assert settled, "35초가 넘으면 확정된 조각이 있어야 한다"
        pieces += settled
        wasted += len(heard) - len(settled)
        begin = settled[-1]["end_sample"]
        runs += 1
    pieces += pieces_of(engine.hear(cut(wav, begin, total, scratch), begin))
    return pieces, runs, wasted


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--engine", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--windows", nargs="+", required=True)
    parser.add_argument("--backend", default="cpu")
    parser.add_argument("--threads", type=int, default=6)
    parser.add_argument("--language", default="ko")
    parser.add_argument("--words")
    parser.add_argument("--rehear", action="store_true")
    parser.add_argument("wavs", nargs="+", type=Path)
    options = parser.parse_args()
    options.out.mkdir(parents=True, exist_ok=True)
    engine = Engine(options)
    is_same = True
    for wav in options.wavs:
        name = f"{wav.stem}.{options.backend}.{options.language}" + (".words" if options.words else "") + (".rehear" if options.rehear else "")
        whole = pieces_of(engine.hear(wav))
        (options.out / f"{name}.whole.json").write_text(json.dumps(whole, ensure_ascii=False))
        for kind in options.windows:
            scratch = options.out / f"{name}.{kind.replace(':', '')}.wav"
            grown, runs, wasted = heard_while_growing(engine, wav, kind, scratch)
            scratch.unlink()
            (options.out / f"{name}.{kind.replace(':', '')}.json").write_text(json.dumps(grown, ensure_ascii=False))
            words = sum(len(piece["words"]) for piece in whole)
            changes, recovered = (sum(len(piece[name]) for piece in whole) for name in ("changes", "recovered"))
            verdict = "같다" if grown == whole else "다르다"
            is_same &= grown == whole
            print(
                f"{name} {kind}: {verdict}. 조각 {len(whole)}, 단어 {words}, 바꾼 곳 {changes}, 되찾은 곳 {recovered},"
                f" 미리 {runs}번, 버린 조각 {wasted}",
                flush=True,
            )
    sys.exit(0 if is_same else 1)


if __name__ == "__main__":
    main()
