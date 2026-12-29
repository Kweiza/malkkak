#!/usr/bin/env python3
"""「자주 쓰는 단어」 를 재는 묶음을 만든다.

  uv run --group sets python word_sets.py <폴더>

폴더에 <묶음>.tsv(음성 경로, 정답), <묶음>.list(음성 경로), <단어 목록>.words(mg-asr --words 가
읽는 꼴)를 쓴다. 정답이 들어 있으므로 저장소에 넣지 않는다.

  이름이 tune 으로 끝나는 묶음에서 규칙과 상수를 골랐고, judge 로 끝나는 묶음은 상수를
  고정한 뒤에만 돌렸다. 두 쪽은 발화도 관계없는 단어도 겹치지 않는다.

word_lists/ 에 있는 것:
  fleurs_names.tsv  FLEURS 의 묶음, 문장 번호, 정답 글에 나오는 고유 명사(뒤 칸은 발음 별칭).
                    train 과 dev 는 모델이 틀린 것에서, test 는 전사 결과를 보기 전에 정답만
                    보고 골랐다.
  unrelated_*.txt   한국어 위키백과 제목(kowiki 20261201)에서 무작위로 뽑은 1,000개씩. FLEURS 와
                    HiKE 의 정답에 나오는 말은 뺐다. short 는 한글 두세 글자짜리만 모은 것이다.
                    (문서 제목, CC BY-SA 4.0)
  it_terms.tsv      docs/SPEC.md 8 의 용어, 읽는 법, tune 과 judge 의 문장.
"""

from __future__ import annotations

import itertools
import json
import random
import re
import subprocess
import sys
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path

from runs import FLEURS, HOME, fleurs_audio, load_fleurs

LISTS = Path(__file__).with_name("word_lists")
HIKE = HOME / "datasets/hike"
SPEECH = HOME / "datasets/it-terms-tts"
MAX_WORDS = 1000  # malgyeol_asr.h 의 MG_ASR_LIST_MAX_WORDS

# macOS 의 say 목소리. 두 묶음의 목소리와 문장이 서로 다르다.
VOICES = {
    "tune": ["Eddy (Korean (South Korea))", "Flo (Korean (South Korea))", "Shelley (Korean (South Korea))"],
    "judge": ["Yuna", "Reed (Korean (South Korea))", "Sandy (Korean (South Korea))"],
}

HIKE_TOPICS = {
    "tune": {"business", "academic", "medical", "entertainment"},
    "judge": {"software development"},
}
PARTICLES = re.compile("(들|에|에서|으로|로|까지|부터|이나|과|와|하|되|했|된|한|할)*(은|는|이|가|을|를|의|도|만|며|고|다)?")
# 영어로 섞어 쓴 말 가운데 등록할 것: 흔한 짧은 낱말은 사람이 등록하지 않는다
MIN_SWITCHED_LETTERS = 8


@dataclass(frozen=True)
class Listed:
    text: str
    readings: tuple[str, ...] = ()

    def line(self) -> str:
        return "\t".join((self.text, *self.readings))


def read_rows(name: str) -> list[list[str]]:
    return [line.split("\t") for line in (LISTS / name).read_text().splitlines()]


def unrelated(name: str) -> list[Listed]:
    return [Listed(row[0]) for row in read_rows(f"unrelated_{name}.txt")]


def fleurs_names(splits: Iterable[str]) -> dict[tuple[str, str], list[Listed]]:
    """(묶음, 문장 번호) -> 이름들"""
    out: dict[tuple[str, str], list[Listed]] = {}
    for split, sentence, name, *readings in read_rows("fleurs_names.tsv"):
        if split in splits:
            out.setdefault((split, sentence), []).append(Listed(name, tuple(readings)))
    return out


def plain(words: Iterable[Listed]) -> list[Listed]:
    """발음 별칭을 뺀 목록"""
    return [Listed(word.text) for word in words]


def distinct(words: Iterable[Listed]) -> list[Listed]:
    return list(dict.fromkeys(words))


def hike_words(rows: list[dict]) -> list[Listed]:
    """자료의 외래어 표(영어, 한글 읽기)와 영어로 섞어 쓴 긴 낱말(별칭 없음)."""
    readings: dict[str, list[str]] = {}
    spelled: dict[str, str] = {}  # 소문자로 적은 꼴 -> 처음 나온 꼴

    def entry(word: str) -> list[str]:
        return readings.setdefault(spelled.setdefault(word.lower(), word), [])

    for row in rows:
        for pair in json.loads(row["loanwords"] or "[]"):
            word = pair["English"].strip()
            if re.fullmatch(r"[A-Za-z][A-Za-z\-/& ]*", word) and pair["Korean"] not in entry(word):
                entry(word).append(pair["Korean"])
        written = {
            re.sub("[^a-z]", "", word.lower()): word
            for word in re.findall(r"[A-Za-z][A-Za-z\-/&]*[A-Za-z]", row["text"])
        }
        for word in re.findall(r"<tag ([A-Za-z][A-Za-z\-/&]*)>", row["text_pier_labeled"] or ""):
            if len(word) >= MIN_SWITCHED_LETTERS:
                entry(written.get(word, word))
    return [Listed(word, tuple(known)) for word, known in readings.items()]


def load_hike() -> list[dict]:
    """parquet 에 든 음성(16 kHz mono WAV)을 풀고 나머지 칸을 돌려준다."""
    import pyarrow.parquet as parquet

    audio = HIKE / "audio"
    audio.mkdir(exist_ok=True)
    rows = []
    for batch in parquet.ParquetFile(HIKE / "test-00000-of-00001.parquet").iter_batches(64):
        for row in batch.to_pylist():
            path = audio / f"{Path(row['sample_id']).name}.wav"
            if not path.exists():
                path.write_bytes(row["audio"]["bytes"])
            rows.append({**row, "audio": path})
    return rows


def synthesize(purpose: str) -> list[tuple[Path, str]]:
    """용어가 든 문장을 이 맥의 음성 합성으로 읽힌다. 사람 음성이 아니다."""
    out = []
    folder = SPEECH / purpose
    folder.mkdir(parents=True, exist_ok=True)
    for number, (word, reading, *sentences) in enumerate(read_rows("it_terms.tsv")):
        sentence = sentences[0 if purpose == "tune" else 1]
        for voice in VOICES[purpose]:
            path = folder / f"{number:02d}-{voice.split()[0].lower()}.wav"
            if not path.exists():
                subprocess.run(
                    ["say", "-v", voice, "-o", str(path), "--file-format=WAVE", "--data-format=LEI16@16000"]
                    + [sentence.format(reading)],
                    check=True,
                )
            out.append((path, sentence.format(word)))
    return out


def touching_words(texts: Iterable[str], count: int = MAX_WORDS) -> list[Listed]:
    """남남인 두 낱말에 걸친 말. 「이 정도는」 에서 「이정」. 하나도 바뀌지 않아야 하는 함정이다.

    뒷 낱말의 남는 부분이 조사뿐이면 뺀다. 「독일 도시에」 를 「독일도시에」 로 적는 것은 등록한 꼴로 붙여 쓴 것이다.
    """
    found: dict[str, None] = {}
    starts = set()
    for text in texts:
        tokens = [re.sub("[^가-힣]+$", "", token) for token in text.split()]
        starts.update(token[:size] for token in tokens for size in (2, 3, 4))
        for first, second in itertools.pairwise(tokens):
            if re.fullmatch("[가-힣]{1,2}", first) and re.fullmatch("[가-힣]{2,}", second):
                for size in (1, 2):
                    if len(second) > size and not PARTICLES.fullmatch(second[size:]):
                        found[first + second[:size]] = None
    words = sorted(word for word in found if word not in starts)
    return [Listed(word) for word in random.Random(0).sample(words, min(count, len(words)))]


def extract_fleurs(split: str) -> None:
    if not (FLEURS / "audio" / split).is_dir():
        (FLEURS / "audio").mkdir(exist_ok=True)
        subprocess.run(["tar", "-xzf", str(FLEURS / f"{split}.tar.gz"), "-C", str(FLEURS / "audio")], check=True)


class Writer:
    def __init__(self, folder: Path) -> None:
        self.folder = folder
        folder.mkdir(parents=True, exist_ok=True)

    def audio(self, name: str, rows: list[tuple[Path, str]]) -> None:
        (self.folder / f"{name}.tsv").write_text("".join(f"{path}\t{' '.join(text.split())}\n" for path, text in rows))
        (self.folder / f"{name}.list").write_text("".join(f"{path}\n" for path, _ in rows))
        print(f"{name}: 발화 {len(rows)}개")

    def words(self, name: str, words: list[Listed], others: list[Listed], total: int = MAX_WORDS) -> None:
        known = {word.text.lower() for word in words}
        others = [other for other in others if other.text.lower() not in known]
        lines = [word.line() for word in (words + others)[: max(total, len(words))]]
        (self.folder / f"{name}.words").write_text("".join(f"{line}\n" for line in lines))
        print(f"  {name}: 단어 {len(lines)}개(고른 것 {len(words)}개, 나머지는 관계없는 것)")


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    write = Writer(Path(sys.argv[1]))
    hike = load_hike()

    for purpose, splits in (("tune", ("train", "dev")), ("judge", ("test",))):
        names = fleurs_names(splits)
        rows = []
        for split in splits:
            extract_fleurs(split)
            for spoken in load_fleurs(split):
                # 고르는 묶음은 이름이 든 발화만, 판정은 시험 묶음 전체
                if purpose == "judge" or (split, spoken.sentence_id) in names:
                    rows.append((fleurs_audio(spoken, split), spoken.text))
        write.audio(f"fleurs-{purpose}", rows)
        words = distinct(word for listed in names.values() for word in listed)
        write.words(f"fleurs-{purpose}-names", words, unrelated(purpose))
        if purpose == "judge":
            write.words("fleurs-judge-names-100", words, unrelated(purpose), len(words) + 100)
            write.words("fleurs-judge-unrelated", [], unrelated(purpose))
            write.words("fleurs-judge-short", [], unrelated("short"))
        write.words(f"fleurs-{purpose}-touching", [], touching_words(text for _, text in rows))
        # 뉴스와 백과 글에 영어 용어를 별칭과 함께 등록한 것: 온라인, 팀, 시스템 같은 말이 섞여 나온다
        terms = hike_words([row for row in hike if row["category"] in HIKE_TOPICS[purpose]])
        write.words(f"fleurs-{purpose}-terms", terms, unrelated(purpose))

    for purpose, topics in HIKE_TOPICS.items():
        rows = [row for row in hike if row["category"] in topics]
        words = hike_words(rows)
        if purpose == "tune":  # 다섯에 둘만 썼다
            rows = [row for number, row in enumerate(rows) if number % 5 in (0, 4)]
        write.audio(f"hike-{purpose}", [(row["audio"], row["text"]) for row in rows])
        write.words(f"hike-{purpose}-alias", words, unrelated(purpose))
        write.words(f"hike-{purpose}-plain", plain(words), unrelated(purpose))
        if purpose == "judge":
            write.words("hike-judge-unrelated", [], unrelated(purpose))

    terms = [Listed(word, (reading,) if reading != word else ()) for word, reading, *_ in read_rows("it_terms.tsv")]
    for purpose in VOICES:
        write.audio(f"speech-{purpose}", synthesize(purpose))
        write.words(f"speech-{purpose}-alias", terms, unrelated(purpose))
        write.words(f"speech-{purpose}-plain", plain(terms), unrelated(purpose))


if __name__ == "__main__":
    main()
