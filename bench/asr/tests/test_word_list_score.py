import json

import pytest

from runs import Transcript, Word
from word_list_score import count_mentions, score, undo
from word_sets import Listed, distinct, fleurs_names, hike_words, plain, read_rows, touching_words, unrelated


def test_mentions_follow_how_each_script_is_written():
    assert count_mentions("피그마", "시안은 피그마에, 피그마 파일은") == 2  # 조사가 붙어도 센다
    assert count_mentions("피그마", "홍피그마") == 0  # 어절의 처음부터 맞아야 한다
    assert count_mentions("에드 데이비", "장관 에드데이비는") == 1  # 띄어쓰기는 가리지 않는다
    assert count_mentions("이정", "이 정도는") == 0  # 짧은 말이 띄어 적혀 있으면 다른 말이다
    assert count_mentions("애플 페이", "애플 페이가 애플페이로") == 2
    assert count_mentions("API", "api를 바꾼다. APIs") == 1  # 로마자는 낱말 단위
    assert count_mentions("real-time", "Realtime으로") == 1
    assert count_mentions("One UI", "one ui에서는") == 1


def change(first, count, original, text, index=0):
    return dict(first_word=first, word_count=count, original=original, text=text, list_index=index, score_gap=-1.0)


def transcript(text, changes):
    return Transcript("a.wav", text, [Word(word, 0, 0) for word in text.split()], {"changes": changes})


def test_undo_restores_words_of_any_length():
    changes = [change(1, 2, "원유아에서는", "One UI에서는"), change(4, 1, "피그 마에", "Figma에")]
    assert undo("이 One UI에서는 먼저 Figma에 둔다".split(), changes) == "이 원유아에서는 먼저 피그 마에 둔다"
    assert undo(["그대로"], []) == "그대로"
    with pytest.raises(ValueError):
        undo(["말"], [change(-1, 0, "발", "말")])


def test_score_tells_right_changes_from_intruders():
    words = [["쾰른"], ["도커"]]
    reference = {"a.wav": "그는 쾰른에서 토커를 만났다"}
    run = transcript("그는 쾰른에서 도커를 만났다", [change(1, 1, "쿠엘른에서", "쾰른에서"), change(2, 1, "토커를", "도커를", 1)])
    tally = score(reference, {"a.wav": run}, words)
    assert (tally.mentions, tally.right_before, tally.right_after) == (1, 0, 1)
    right, wrong = tally.verdicts
    assert right.errors < 0 and not right.intruded
    assert wrong.errors > 0 and wrong.intruded
    assert tally.base[0].errors == 2 and tally.listed[0].errors == 1


def test_an_intruder_is_found_even_when_the_word_is_said_elsewhere():
    run = transcript("도커를 켜고 도커를 만났다", [change(2, 1, "토커를", "도커를")])
    tally = score({"a.wav": "도커를 켜고 토커를 만났다"}, {"a.wav": run}, [["도커"]])
    assert tally.verdicts[0].intruded


def test_joining_two_other_words_is_an_error():
    run = transcript("이정도는 괜찮다", [change(0, 1, "이 정도는", "이정도는")])
    tally = score({"a.wav": "이 정도는 괜찮다"}, {"a.wav": run}, [["이정"]])
    assert tally.verdicts[0].errors > 0 and tally.verdicts[0].intruded
    assert tally.mentions == 0
    assert tally.listed[0].errors == 0 and tally.listed_spaced[0].errors == 1


def test_words_that_touch_are_not_words_of_the_text():
    texts = ["이 정도는 괜찮다", "그 이정표는 멀다", "독일 도시에 산다"]
    # 「이정」 은 다른 낱말의 첫머리이고, 「이정도」 와 「독일도시」 는 뒤에 조사만 남는다
    assert {word.text for word in touching_words(texts)} == {"그이", "그이정", "독일도"}


def test_an_alias_in_the_reference_counts_as_spoken():
    run = transcript("Figma 파일", [change(0, 1, "피그마", "Figma")])
    tally = score({"a.wav": "피그마 파일"}, {"a.wav": run}, [["Figma", "피그마"]])
    assert not tally.verdicts[0].intruded and tally.verdicts[0].errors > 0  # 표기만 다르다


def test_word_lists_for_tuning_and_judging_do_not_overlap():
    lists = {name: {word.text for word in unrelated(name)} for name in ("tune", "judge", "short")}
    assert all(len(words) == 1000 for words in lists.values())
    assert not lists["tune"] & lists["judge"] and not lists["short"] & (lists["tune"] | lists["judge"])
    tune, judge = fleurs_names(("train", "dev")), fleurs_names(("test",))
    assert tune and judge and not {split for split, _ in tune} & {split for split, _ in judge}
    assert all(a != b for _, _, a, b in read_rows("it_terms.tsv"))


def test_hike_words_come_from_loanwords_and_long_switched_words():
    row = {
        "text": "이번 Deployment 는 bug 때문에",
        "loanwords": json.dumps([{"English": "bug", "Korean": "버그"}, {"English": "Bug", "Korean": "벅"}]),
        "text_pier_labeled": "<tag deployment> <tag bug> <tag for>",
    }
    assert hike_words([row]) == [Listed("bug", ("버그", "벅")), Listed("Deployment")]
    assert plain([Listed("bug", ("버그",))]) == [Listed("bug")]
    assert distinct([Listed("a"), Listed("b"), Listed("a")]) == [Listed("a"), Listed("b")]
