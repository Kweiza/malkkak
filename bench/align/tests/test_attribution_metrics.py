import pytest

from attribution_metrics import (
    UNPAIRED, cp_error, english_tokens, explode, korean_characters, map_speakers, match_words, speaker_errors, tcp_error,
)
from words import Word


def speech(speaker, start, *texts, step=0.5):
    return [Word(text, start + i * step, start + (i + 1) * step, speaker) for i, text in enumerate(texts)]


REFERENCE = speech("A", 0, "we", "should", "start") + speech("B", 2, "yeah") + speech("A", 3, "with", "the", "budget")


def renamed(words, names):
    return [Word(w.text, w.start, w.end, names[w.speaker]) for w in words]


def test_speaker_names_do_not_matter():
    hypothesis = renamed(REFERENCE, {"A": 5, "B": 0})
    errors, mapping = cp_error(REFERENCE, hypothesis)
    assert (errors.errors, errors.length) == (0, 7)
    assert mapping == {"A": "5", "B": "0"}
    assert tcp_error(REFERENCE, hypothesis).errors == 0


def test_one_word_given_to_the_wrong_speaker_costs_a_deletion_and_an_insertion():
    hypothesis = renamed(REFERENCE, {"A": 1, "B": 1})
    errors, _ = cp_error(REFERENCE, hypothesis)
    assert (errors.errors, errors.insertions, errors.deletions) == (2, 1, 1)


def test_words_without_a_speaker_are_counted_not_dropped():
    hypothesis = renamed(REFERENCE, {"A": 1, "B": None})
    errors, _ = cp_error(REFERENCE, hypothesis)
    # 모르는 화자도 한 사람으로 보고 짝지으므로 여기서는 B 와 짝이 된다
    assert errors.errors == 0
    extra = hypothesis + speech(None, 5, "oops")
    assert cp_error(REFERENCE, extra)[0].insertions == 1


def test_errors_of_each_speaker_add_up_to_the_whole():
    # B 의 말은 화자를 모르는 단어로 나왔고, 정답에 없는 사람(번호 7)이 두 단어를 더 말했다
    hypothesis = renamed(REFERENCE[1:], {"A": 1, "B": None}) + speech(7, 9, "uh", "huh")
    whole, mapping = cp_error(REFERENCE, hypothesis)
    each = speaker_errors(REFERENCE, hypothesis, mapping)
    assert (each["A"].errors, each["A"].length) == (1, 6)
    assert (each["B"].errors, each["B"].length) == (0, 1)
    assert (each[UNPAIRED].insertions, each[UNPAIRED].length) == (2, 0)
    assert sum(e.errors for e in each.values()) == whole.errors


def test_a_speaker_without_a_pair_does_not_take_the_unknown_words():
    hypothesis = renamed(REFERENCE, {"A": 1, "B": None})
    each = speaker_errors(REFERENCE, hypothesis, {"A": "1"})
    assert each["B"].deletions == 1 and each[UNPAIRED].insertions == 1


def test_tcp_rejects_the_same_words_at_another_time():
    late = [Word(w.text, w.start + 60, w.end + 60, w.speaker) for w in REFERENCE]
    assert cp_error(REFERENCE, late)[0].errors == 0
    assert tcp_error(REFERENCE, late).errors > 0


def test_matching_ignores_speakers_and_prefers_the_nearest_time():
    reference = [Word("yeah", 1.0, 1.2, "A"), Word("yeah", 1.4, 1.6, "B"), Word("no", 9.0, 9.2, "A")]
    hypothesis = [Word("yeah", 1.38, 1.6, 0), Word("no", 12.0, 12.2, 1)]
    assert match_words(reference, hypothesis) == [(1, 0)]


def test_speaker_map_is_one_to_one():
    pairs = [("A", 0)] * 5 + [("B", 0)] * 3 + [("B", 1)] * 2 + [("A", None)]
    assert map_speakers(pairs) == {0: "A", 1: "B"}


@pytest.mark.parametrize(
    "text, tokens",
    [("Mm-hmm.", ["mm", "hmm"]), ("T_V_", ["tv"]), ("it's", ["it's"]), ("OK,", ["okay"]), ("'Kay", ["kay"]), ("...", []),
     ("50%.", ["50%"])],
)
def test_english_tokens(text, tokens):
    assert english_tokens(text) == tokens


def test_korean_words_become_characters_with_their_own_times():
    characters = explode([Word("네, 맞아요.", 1.0, 2.0, 3)], korean_characters)
    assert "".join(c.text for c in characters) == "네맞아요"
    assert characters[0].start == 1.0 and characters[-1].end == pytest.approx(2.0)
    assert all(c.speaker == 3 for c in characters)
