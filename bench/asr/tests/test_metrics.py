import pytest

from metrics import (
    CONDITIONS,
    NORMALIZED,
    RAW,
    SPACED,
    Counts,
    cer_counts,
    count_edits,
    latin_recall,
    normalize,
    number_recall,
    read_integer,
    read_number,
    wer_counts,
)

SPACED_NUMBERS = CONDITIONS[3]


@pytest.mark.parametrize(
    "number, text",
    [
        (0, "영"),
        (1, "일"),
        (10, "십"),
        (11, "십일"),
        (105, "백오"),
        (1100, "천백"),
        (2026, "이천이십육"),
        (10000, "만"),
        (12345, "만이천삼백사십오"),
        (110000, "십일만"),
        (100000000, "일억"),
        (100010000, "일억만"),
        (300000000000, "삼천억"),
    ],
)
def test_read_integer(number, text):
    assert read_integer(number) == text


def test_read_number_handles_commas_and_decimals():
    assert read_number("1,500") == "천오백"
    assert read_number("3.14") == "삼점일사"
    assert read_number("0.05") == "영점영오"
    assert read_number("1" * 25) == "일" * 25


def test_normalize_conditions():
    text = "AI는 1,500명, 3.5%(약)였다."
    assert normalize(text, RAW) == text
    assert normalize(text, SPACED) == "ai는 1500명 35 약 였다"
    assert normalize(text, SPACED_NUMBERS) == "ai는 천오백명 삼점오 약 였다"
    assert normalize(text, NORMALIZED) == "ai는천오백명삼점오약였다"


def test_normalize_joins_decomposed_hangul():
    assert normalize("\u1112\u1161\u11ab", RAW) == "한"


def test_edit_counts_separate_the_kinds():
    assert count_edits("가나다라", "가마다") == Counts(1, 1, 0, 4)
    assert count_edits("가나", "가나나나") == Counts(0, 0, 2, 2)
    assert (Counts(1, 1, 0, 4) + Counts(0, 0, 2, 6)).rate() == pytest.approx(0.4)


def test_cer_ignores_spacing_and_number_notation_only_when_asked():
    reference, hypothesis = "겨우 2주 만에", "겨우 이 주 만에."
    assert cer_counts(reference, hypothesis).errors == 0
    assert cer_counts(reference, hypothesis, SPACED).errors > 0
    assert cer_counts("가나", "").rate() == 1.0


def test_wer_counts_words():
    assert wer_counts("나는 학교에 간다", "나는 학교 간다", SPACED) == Counts(1, 0, 0, 3)
    with pytest.raises(ValueError):
        wer_counts("가", "가", NORMALIZED)


def test_number_recall_compares_the_reading():
    assert number_recall("2주 동안 1,500명", "이 주 동안 천오백 명") == (2, 2)
    assert number_recall("2주 동안 1,500명", "이 주 동안 천육백 명") == (1, 2)
    assert number_recall("숫자가 없다", "숫자가 없다") == (0, 0)


def test_number_recall_rejects_a_longer_number():
    assert number_recall("약 2주", "약 12주") == (0, 1)
    assert number_recall("약 20명", "약 200명") == (0, 1)
    assert number_recall("약 2주", "약 두 주") == (0, 1)


def test_adjacent_numbers_are_not_joined_by_a_comma():
    assert cer_counts("2007, 2008년", "2007,2008년").errors == 0
    assert normalize("12,34,567원", SPACED_NUMBERS) == "십이 삼만사천오백육십칠원"


def test_number_recall_looks_at_the_neighbours():
    assert number_recall("총 50명", "백 50명") == (0, 1)  # 앞 글자가 숫자로 바뀜
    assert number_recall("사람 2명", "사람이 2명") == (1, 1)  # 조사가 붙었을 뿐이다
    assert number_recall("약 2명", "약 이십 이명") == (0, 1)


def test_latin_recall():
    assert latin_recall("비슈케크(Bishkek)가 AI 를", "비슈케크 bishkek가 ai를") == (2, 2)
    assert latin_recall("비슈케크(Bishkek)가", "비슈케크가") == (0, 1)
    assert latin_recall("AI", "AIM") == (0, 1)
    assert latin_recall("AI 를", "the AI 를") == (1, 1)
