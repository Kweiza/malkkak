"""한국어 전사 지표. 순수 함수만 둔다.

CER 은 글자(음절) 단위, WER 은 띄어쓰기로 나눈 어절 단위다. 비율은 여러 발화의
편집 횟수를 모두 더한 뒤 정답 길이의 합으로 나눈다(발화별 평균이 아니다).
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass

from rapidfuzz.distance import Levenshtein

_DIGITS = "영일이삼사오육칠팔구"
_SMALL_UNITS = ["", "십", "백", "천"]
_LARGE_UNITS = ["", "만", "억", "조", "경"]
_NUMERAL_CHARS = set(_DIGITS + "십백천만억조경점")
# 쉼표는 세 자리씩 딱 맞을 때만 천 단위로 본다: "1,500" 은 한 수, "2007,2008" 은 두 수
_NUMBER = re.compile(r"(?:\d{1,3}(?:,\d{3})+(?!\d)|\d+)(?:\.\d+)?")
_LATIN = re.compile(r"[A-Za-z]+")


@dataclass(frozen=True)
class Condition:
    """무엇을 같다고 볼지. 이름은 보고서 표의 줄 이름이다."""

    name: str
    spaces: bool
    punctuation: bool
    case: bool
    numbers: bool  # True 면 아라비아 숫자를 한자어 읽기로 바꿔 '2주' 와 '이 주' 를 같게 본다


RAW = Condition("원문 그대로", spaces=True, punctuation=True, case=True, numbers=False)
CONDITIONS = [
    RAW,
    Condition("문장부호 · 대소문자 무시, 띄어쓰기 포함", True, False, False, False),
    Condition("문장부호 · 대소문자 무시, 띄어쓰기 제외", False, False, False, False),
    Condition("문장부호 · 대소문자 무시, 숫자 읽기로 통일, 띄어쓰기 포함", True, False, False, True),
    Condition("문장부호 · 대소문자 무시, 숫자 읽기로 통일, 띄어쓰기 제외", False, False, False, True),
]
SPACED = CONDITIONS[1]
_SPACED_NUMBERS = CONDITIONS[3]
NORMALIZED = CONDITIONS[4]  # 합격 판정에 쓰는 조건


@dataclass(frozen=True)
class Counts:
    substitutions: int = 0
    deletions: int = 0
    insertions: int = 0
    length: int = 0

    def __add__(self, other: Counts) -> Counts:
        return Counts(
            self.substitutions + other.substitutions,
            self.deletions + other.deletions,
            self.insertions + other.insertions,
            self.length + other.length,
        )

    @property
    def errors(self) -> int:
        return self.substitutions + self.deletions + self.insertions

    def rate(self) -> float:
        return self.errors / self.length if self.length else float("nan")


def read_integer(number: int) -> str:
    """정수를 한자어로 읽는다: 2026 -> 이천이십육."""
    if number == 0:
        return "영"
    out = []
    for unit in range(len(_LARGE_UNITS)):
        number, group = divmod(number, 10000)
        if group:
            text = ""
            for place in range(3, -1, -1):
                digit = group // 10**place % 10
                if digit:
                    text += ("" if digit == 1 and place else _DIGITS[digit]) + _SMALL_UNITS[place]
            # 10000 은 '일만' 이 아니라 '만' 으로 읽는다
            out.append(("" if unit == 1 and group == 1 else text) + _LARGE_UNITS[unit])
    return "".join(reversed(out))


def read_number(token: str) -> str:
    whole, _, fraction = token.replace(",", "").partition(".")
    if len(whole) > 20:  # 읽는 단위를 넘는 자릿수는 한 자씩
        text = "".join(_DIGITS[int(digit)] for digit in whole)
    else:
        text = read_integer(int(whole))
    if fraction:
        text += "점" + "".join(_DIGITS[int(digit)] for digit in fraction)
    return text


def normalize(text: str, condition: Condition) -> str:
    text = unicodedata.normalize("NFC", text)
    if condition.numbers:
        text = _NUMBER.sub(lambda match: read_number(match.group()), text)
    if not condition.case:
        text = text.lower()
    if not condition.punctuation:
        # 숫자 사이의 점과 쉼표는 지우고, 낱말 사이의 부호는 빈칸으로 바꾼다
        text = re.sub(r"(?<=\d)[.,](?=\d)", "", text)
        text = "".join(" " if unicodedata.category(char)[0] in "PS" else char for char in text)
    return " ".join(text.split()) if condition.spaces else "".join(text.split())


def count_edits(reference, hypothesis) -> Counts:
    substitutions = deletions = insertions = 0
    for op in Levenshtein.editops(reference, hypothesis):
        substitutions += op.tag == "replace"
        deletions += op.tag == "delete"
        insertions += op.tag == "insert"
    return Counts(substitutions, deletions, insertions, len(reference))


def cer_counts(reference: str, hypothesis: str, condition: Condition = NORMALIZED) -> Counts:
    return count_edits(normalize(reference, condition), normalize(hypothesis, condition))


def wer_counts(reference: str, hypothesis: str, condition: Condition) -> Counts:
    if not condition.spaces:
        raise ValueError("WER 은 띄어쓰기가 있어야 센다")
    return count_edits(normalize(reference, condition).split(), normalize(hypothesis, condition).split())


def _spans(reference: str, pattern: re.Pattern) -> tuple[str, list[tuple[int, int]]]:
    """정규화한 정답과, 그 안에서 pattern 에 맞는 말이 차지한 구간."""
    text, spans, position = "", [], 0
    for match in pattern.finditer(reference):
        text += normalize(reference[position : match.start()], NORMALIZED)
        begin = len(text)
        text += normalize(match.group(), NORMALIZED)
        spans.append((begin, len(text)))
        position = match.end()
    return text + normalize(reference[position:], NORMALIZED), spans


def _recall(reference: str, hypothesis: str, pattern: re.Pattern, extends) -> tuple[int, int]:
    """extends(글자, 띄어 썼는지): 바로 옆에 새로 생긴 이 글자가 말을 다른 말로 바꾸는가."""
    text, spans = _spans(reference, pattern)
    spaced = normalize(hypothesis, _SPACED_NUMBERS)
    hyp = spaced.replace(" ", "")
    gaps, position = set(), 0  # hyp 의 이 자리 앞에 빈칸이 있었다
    for word in spaced.split():
        gaps.add(position)
        position += len(word)

    wrong = [False] * len(text)
    new: dict[tuple[str, int], int] = {}  # (갈래, 정답 자리) -> 전사 자리
    for op in Levenshtein.editops(text, hyp):
        if op.tag != "insert":
            wrong[op.src_pos] = True
        if op.tag == "insert":
            new.setdefault(("처음", op.src_pos), op.dest_pos)
            new["끝", op.src_pos] = op.dest_pos
        elif op.tag == "replace":
            new["바뀜", op.src_pos] = op.dest_pos

    def changes_word(before: int | None, after: int | None) -> bool:
        left = before is not None and extends(hyp[before], before + 1 in gaps)
        return left or (after is not None and extends(hyp[after], after in gaps))

    right = 0
    for begin, end in spans:
        inside = any(wrong[begin:end]) or any(("처음", at) in new for at in range(begin + 1, end))
        # 앞뒤에 같은 갈래의 글자가 덧붙으면 다른 말이다: 2 -> 12
        before = new.get(("끝", begin), new.get(("바뀜", begin - 1)))
        after = new.get(("처음", end), new.get(("바뀜", end)))
        right += not (inside or changes_word(before, after))
    return right, len(spans)


def _extends_number(char: str, apart: bool) -> bool:
    # 띄어 쓴 「이」는 숫자가 아니라 앞말의 조사이거나 관형사다: "사람이 2명"
    return char in _NUMERAL_CHARS and not (apart and char == "이")


def _extends_latin(char: str, apart: bool) -> bool:
    return char.isascii() and char.isalpha() and not apart


def number_recall(reference: str, hypothesis: str) -> tuple[int, int]:
    """정답에 아라비아 숫자로 적힌 수 가운데 (맞게 받아쓴 수, 전체). 표기는 달라도 읽기가 같으면 맞다."""
    return _recall(reference, hypothesis, _NUMBER, _extends_number)


def latin_recall(reference: str, hypothesis: str) -> tuple[int, int]:
    """정답에 로마자로 적힌 낱말 가운데 (맞게 받아쓴 수, 전체). 대소문자는 가리지 않는다."""
    return _recall(reference, hypothesis, _LATIN, _extends_latin)
