#!/usr/bin/env python3
"""「자주 쓰는 단어」 가 무엇을 바꿨는지 센다.

  uv run python word_list_score.py <word_sets.py 가 만든 폴더> <결과 폴더>

결과 폴더에서 <단어 목록>.jsonl(mg-asr --words)을 찾아 한 줄씩 적는다. 단어 없이 돌린
<묶음>.jsonl 이 있으면, 바뀐 자리를 모두 되돌린 글이 그것과 같은지도 확인한다.
--changes 를 붙이면 나빠졌거나 말하지 않은 단어로 바뀐 자리를 하나씩 보여 준다.
"""

from __future__ import annotations

import re
import sys
from collections.abc import Sequence
from dataclasses import dataclass, field
from pathlib import Path

from metrics import NORMALIZED, SPACED, Counts, cer_counts, normalize
from runs import Transcript, load_run
from score import cer_difference, percent, table

_LATIN_RUN = re.compile(r"[a-z]+")
MIN_RESPACED_SYLLABLES = 4


@dataclass(frozen=True)
class Verdict:
    """바뀐 자리 하나"""

    original: str
    text: str
    score_gap: float
    errors: int  # 이 자리만 바꿨을 때 정답과의 글자 차이가 는 수. 띄어쓰기도 센다
    intruded: bool  # 이 자리를 바꾸자 등록한 단어가 정답에서보다 많아졌다


@dataclass
class Tally:
    base: list[Counts] = field(default_factory=list)
    listed: list[Counts] = field(default_factory=list)
    base_spaced: list[Counts] = field(default_factory=list)
    listed_spaced: list[Counts] = field(default_factory=list)
    verdicts: list[Verdict] = field(default_factory=list)
    mentions: int = 0
    right_before: int = 0
    right_after: int = 0


def _latin(text: str) -> str:
    joined = re.sub(r"(?<=[a-z])[-/&](?=[a-z])", "", text.lower())
    return " ".join(_LATIN_RUN.findall(joined))


def count_mentions(word: str, text: str) -> int:
    """글에 이 단어가 나온 횟수. 로마자는 낱말 단위, 한글은 어절의 처음부터 맞춘다(뒤에 조사가 붙는다).

    띄어쓰기는 가리지 않지만, 짧은 말이 단어보다 더 띄어 적혀 있으면 남남인 두 낱말로 본다:
    「이 정도는」 은 「이정」 이 아니다.
    """
    if re.search("[A-Za-z]", word):
        return len(re.findall(rf"\b{re.escape(_latin(word))}\b", _latin(text)))
    want = normalize(word, NORMALIZED)
    tokens = [normalize(token, NORMALIZED) for token in text.split()]
    reach = len(tokens) if len(want) >= MIN_RESPACED_SYLLABLES else len(word.split())
    return sum("".join(tokens[at : at + reach]).startswith(want) for at in range(len(tokens)))


def count_any(forms: list[str], text: str) -> int:
    return sum(count_mentions(form, text) for form in forms)


def undo(words: Sequence[str], changes: list[dict]) -> str:
    """바뀐 자리를 모두 되돌린 글"""
    out, at = [], 0
    for change in changes:
        first = change["first_word"]
        if first < 0:
            raise ValueError("단어 시각을 못 맞춘 조각이라 되돌릴 자리를 모른다")
        out += [*words[at:first], change["original"]]
        at = first + change["word_count"]
    return " ".join([*out, *words[at:]])


def judge(reference: str, run: Transcript, words: list[list[str]], tally: Tally) -> None:
    changes = run.record["changes"]
    tokens = [word.text for word in run.words]
    base = undo(tokens, changes)
    tally.base.append(cer_counts(reference, base))
    tally.listed.append(cer_counts(reference, run.text))
    tally.base_spaced.append(cer_counts(reference, base, SPACED))
    tally.listed_spaced.append(cer_counts(reference, run.text, SPACED))
    for change in changes:
        # 이 자리만 남기고 되돌린 글과, 이 자리만 되돌린 글
        kept = undo(tokens, [other for other in changes if other is not change])
        undone = undo(tokens, [change])
        forms = words[change["list_index"]]
        tally.verdicts.append(
            Verdict(
                change["original"],
                change["text"],
                change["score_gap"],
                cer_counts(reference, kept, SPACED).errors - tally.base_spaced[-1].errors,
                count_any(forms, run.text) > max(count_any(forms, reference), count_any(forms, undone)),
            )
        )
    flat = normalize(reference, NORMALIZED)
    for form, *_ in words:
        if normalize(form, NORMALIZED) in flat and (said := count_mentions(form, reference)):
            tally.mentions += said
            tally.right_before += min(said, count_mentions(form, base))
            tally.right_after += min(said, count_mentions(form, run.text))


def score(references: dict[str, str], runs: dict[str, Transcript], words: list[list[str]]) -> Tally:
    tally = Tally()
    for file, reference in references.items():
        judge(reference, runs[file], words, tally)
    return tally


def row(name: str, count: int, tally: Tally) -> list[str]:
    changes = tally.verdicts
    difference, low, high = cer_difference(tally.base, tally.listed)
    spaced, *_ = cer_difference(tally.base_spaced, tally.listed_spaced)
    hits = f"{tally.right_before} → {tally.right_after} / {tally.mentions}" if tally.mentions else "나오지 않음"
    return [
        name,
        str(count),
        hits,
        str(len(changes)),
        " / ".join(str(sum(rule(c.errors) for c in changes)) for rule in (lambda e: e < 0, lambda e: e == 0, lambda e: e > 0)),
        str(sum(c.intruded for c in changes)),
        f"{percent(sum(tally.base, Counts()).rate())} → {percent(sum(tally.listed, Counts()).rate())}",
        f"{difference * 100:+.3f} ({low * 100:+.3f} ~ {high * 100:+.3f})",
        f"{spaced * 100:+.3f}",
    ]


def main() -> None:
    arguments = [argument for argument in sys.argv[1:] if argument != "--changes"]
    if len(arguments) != 2:
        sys.exit(__doc__)
    sets, results = map(Path, arguments)
    rows, shown = [], []
    for path in sorted(sets.glob("*.words")):
        result = results / f"{path.stem}.jsonl"
        if not result.exists():
            continue
        group = "-".join(path.stem.split("-")[:2])
        lines = (sets / f"{group}.tsv").read_text().splitlines()
        references = {Path(audio).name: text for audio, text in (line.split("\t") for line in lines)}
        words = [line.split("\t") for line in path.read_text().splitlines()]
        runs = load_run(result)
        tally = score(references, runs, words)
        rows.append(row(path.stem, len(words), tally))
        for c in tally.verdicts:
            if c.errors > 0 or c.intruded:
                intruded = ", 끼어듦" if c.intruded else ""
                shown.append(f"{path.stem}: {c.original} → {c.text}  차이 {c.score_gap:.1f}, 오류 {c.errors:+d}{intruded}")
        plain = results / f"{group}.jsonl"
        if plain.exists():
            different = sum(
                undo([word.text for word in runs[file].words], runs[file].record["changes"]) != base.text
                for file, base in load_run(plain).items()
            )
            if different:
                sys.exit(f"{path.stem}: 되돌린 글이 단어 없이 받아 적은 글과 다른 발화가 {different}개")
    header = ["단어 목록", "단어 수", "맞은 말 전 → 후 / 나온 횟수", "바꾼 자리", "나아짐 / 그대로 / 나빠짐"]
    print(table(header + ["말하지 않은 단어", "CER 전 → 후", "CER 차이 %p(95% 구간)", "띄어쓰기까지 센 차이"], rows))
    if "--changes" in sys.argv:
        print("\n" + "\n".join(shown))


if __name__ == "__main__":
    main()
