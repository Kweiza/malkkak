"""통합 전사 지표. 순수 함수만 둔다.

cpWER, tcpWER 은 MeetEval 이 센다. 여기서는 단어를 맞춰 넣는 일과, 단어 하나하나의 화자가 맞는지만 다룬다.
한국어는 bench/asr/metrics.py 의 합격 판정 정규화를 거친 글자를 단어 대신 넣어 cpCER 로 읽는다.
"""

from __future__ import annotations

import re
import unicodedata
from collections import defaultdict
from dataclasses import dataclass

import meeteval
import numpy as np
from scipy.optimize import linear_sum_assignment

from asr_bench import NORMALIZED, count_edits, normalize
from words import Word

UNKNOWN = "unknown"  # 화자를 정하지 못한 단어도 버리지 않고 따로 모은 한 사람의 말로 센다
UNPAIRED = "짝 없는 결과 화자"  # 정답의 누구와도 짝이 되지 못한 번호들. 글이 모두 더함이 된다


def speaker_name(speaker: str | int | None) -> str:
    return UNKNOWN if speaker is None else str(speaker)


def english_tokens(text: str) -> list[str]:
    """소문자로 바꾸고 문장부호를 뺀다. 'T_V_' 는 'tv', 'Mm-hmm' 은 'mm hmm', 'OK' 는 'okay' 다.

    군말(um, yeah, mm-hmm)은 남긴다. 숫자 표기는 통일하지 않는다.
    """
    text = unicodedata.normalize("NFKC", text).lower().replace("_", "").replace("’", "'").replace(".", "")
    tokens = [token.strip("'") for token in re.sub(r"[^\w'%€$£]+", " ", text).split()]
    return ["okay" if token == "ok" else token for token in tokens if token]


def korean_characters(text: str) -> list[str]:
    return list(normalize(text, NORMALIZED))


def explode(words: list[Word], tokenize) -> list[Word]:
    """단어를 셈 단위(영어 토큰, 한국어 글자)로 쪼갠다. 시각은 글자 수에 비례해 나눈다."""
    out = []
    for word in words:
        tokens = tokenize(word.text)
        total = sum(map(len, tokens))
        done = 0
        for token in tokens:
            begin = word.start + (word.end - word.start) * done / total
            done += len(token)
            out.append(Word(token, begin, word.start + (word.end - word.start) * done / total, word.speaker))
    return out


def _segments(words: list[Word]) -> meeteval.io.SegLST:
    return meeteval.io.SegLST(
        [
            {
                "session_id": "s",
                "speaker": speaker_name(w.speaker),
                "words": w.text,
                "start_time": w.start,
                "end_time": max(w.end, w.start),
            }
            for w in words
        ]
    )


@dataclass(frozen=True)
class ErrorCount:
    errors: int = 0
    length: int = 0
    insertions: int = 0
    deletions: int = 0
    substitutions: int = 0

    def __add__(self, other: ErrorCount) -> ErrorCount:
        return ErrorCount(*(a + b for a, b in zip(self.__dict__.values(), other.__dict__.values())))

    @property
    def rate(self) -> float:
        return 100 * self.errors / self.length if self.length else float("nan")


def count_errors(reference: list[str], hypothesis: list[str]) -> ErrorCount:
    return _count(count_edits(reference, hypothesis))


def _count(result) -> ErrorCount:
    return ErrorCount(result.errors, result.length, result.insertions, result.deletions, result.substitutions)


def cp_error(reference: list[Word], hypothesis: list[Word]) -> tuple[ErrorCount, dict[str, str]]:
    """화자마다 이어 붙인 글의 오류를 가장 작게 하는 화자 짝에서 센다. (오류, 정답 화자 -> 결과 화자)"""
    result = meeteval.wer.cpwer(_segments(reference), _segments(hypothesis))
    result = result["s"] if isinstance(result, dict) else result
    return _count(result), {r: h for r, h in result.assignment if r is not None and h is not None}


def speaker_errors(reference: list[Word], hypothesis: list[Word], mapping: dict[str, str]) -> dict[str, ErrorCount]:
    """cp_error 의 짝으로 화자마다 나눠 센 오류. 다 더하면 cp_error 의 오류 수와 같다."""
    spoken, heard = defaultdict(list), defaultdict(list)
    for words, by_speaker in ((reference, spoken), (hypothesis, heard)):
        for word in words:
            by_speaker[speaker_name(word.speaker)].append(word.text)
    out = {name: count_errors(spoken[name], heard.get(mapping.get(name), [])) for name in sorted(spoken)}
    extra = sum(len(texts) for name, texts in heard.items() if name not in mapping.values())
    return out | {UNPAIRED: ErrorCount(errors=extra, insertions=extra)}


def tcp_error(reference: list[Word], hypothesis: list[Word], collar: float = 5.0) -> ErrorCount:
    """cp 와 같되, 시각이 collar 초 넘게 떨어진 단어끼리는 맞춰 주지 않는다."""
    result = meeteval.wer.tcpwer(
        _segments(reference), _segments(hypothesis), collar=collar,
        ref_pseudo_word_timing="none", hyp_pseudo_word_timing="none",
    )
    return _count(result["s"] if isinstance(result, dict) else result)


def match_words(reference: list[Word], hypothesis: list[Word], collar: float = 0.5) -> list[tuple[int, int]]:
    """글이 같고 시작 시각이 collar 초 안인 단어끼리 하나씩 짝짓는다. 시각 차이의 합이 가장 작은 짝이다.

    화자를 보지 않으므로, 이 짝으로 잰 화자 정확도는 배정에 유리하게 기울지 않는다.
    """
    by_text = defaultdict(lambda: ([], []))
    for i, word in enumerate(reference):
        by_text[word.text][0].append(i)
    for j, word in enumerate(hypothesis):
        if word.text in by_text:
            by_text[word.text][1].append(j)
    pairs = []
    for refs, hyps in by_text.values():
        if not hyps:
            continue
        gap = np.abs(np.array([reference[i].start for i in refs])[:, None] - np.array([hypothesis[j].start for j in hyps]))
        rows, cols = linear_sum_assignment(np.where(gap <= collar, gap, 1e6))
        pairs += [(refs[r], hyps[h]) for r, h in zip(rows, cols) if gap[r, h] <= collar]
    return sorted(pairs)


def map_speakers(pairs: list[tuple[str, str | int | None]]) -> dict:
    """(정답 화자, 결과 화자) 쌍에서 맞는 단어가 가장 많아지는 일대일 짝. 결과 화자 -> 정답 화자."""
    refs = sorted({r for r, _ in pairs}, key=str)
    hyps = sorted({h for _, h in pairs if h is not None}, key=str)
    count = np.zeros((len(refs), len(hyps)), dtype=int)
    for r, h in pairs:
        if h is not None:
            count[refs.index(r), hyps.index(h)] += 1
    rows, cols = linear_sum_assignment(-count)
    return {hyps[h]: refs[r] for r, h in zip(rows, cols) if count[r, h] > 0}
