import numpy as np

from aligner import AttributedWord
from evaluate import loudest_speakers, own_utterances, score_words, situations
from recordings import Recording
from words import Word

A, B = "m.A", "m.B"
# A 가 길게 말하는 동안 B 가 1.1초에 짧게 맞장구친다
REFERENCE = [Word("so", 0.0, 0.4, A), Word("the", 0.5, 0.9, A), Word("yeah", 1.1, 1.4, B), Word("plan", 1.0, 1.5, A),
             Word("works", 1.6, 2.0, A), Word("good", 9.0, 9.4, B), Word("then", 9.5, 9.9, B), Word("okay", 10.0, 10.3, B)]
REFERENCE.sort(key=lambda w: w.start)


def test_overlapping_speech_does_not_break_an_utterance():
    groups = [[REFERENCE[i].text for i in u] for u in own_utterances(REFERENCE)]
    assert groups == [["so", "the", "plan", "works"], ["yeah"], ["good", "then", "okay"]]


def test_short_replies_and_changes():
    marks = situations(REFERENCE)
    text = lambda name: [w.text for w, m in zip(REFERENCE, marks[name]) if m]
    assert text("짧은 응답") == ["yeah"]
    assert text("다른 사람 말과 0.5초 안") == ["plan", "yeah", "works"]


def test_word_scores():
    heard = [Word(w.text, w.start, w.end) for w in REFERENCE if w.text != "then"]
    speakers = {"so": 2, "the": 2, "plan": 2, "yeah": 2, "works": 2, "good": 0, "okay": None}
    words = [AttributedWord(Word(w.text, w.start, w.end, speakers[w.text]), 0.9, w.text == "okay", w.text == "yeah", None) for w in heard]
    # 정답 구간에는 마지막 okay 가 빠져 있다
    segments = [(0.0, 2.0, A), (1.1, 1.4, B), (9.0, 9.9, B)]
    recording = Recording("m", REFERENCE, segments, heard, np.zeros((1100, 8), dtype=np.float32))
    counts = {k: v.tolist() for k, v in score_words(recording, [w.word for w in words], words).items()}
    assert counts["모든 단어"] == [5, 7]  # yeah 는 틀렸고 okay 는 모른다
    assert counts["겹친 말"] == [1, 2]
    assert counts["짧은 응답"] == [0, 1]
    assert counts["확실"] == [5, 6] and counts["불확실"] == [0, 1]
    assert counts["정답 구간에 든 단어"] == [5, 6]
    assert counts["화자 모름 비율"] == [1, 7]
    assert counts["겹침 표시 정밀도"] == [1, 1] and counts["겹침 표시 재현율"] == [1, 2]
    assert counts["정답과 짝지은 단어"] == [7, 8]
    unmarked = score_words(recording, [w.word for w in words])
    assert unmarked["모든 단어"].tolist() == [5, 7]
    assert not {"확실", "불확실 비율", "겹침 표시 정밀도"} & set(unmarked)


def test_loudest_speaker_of_each_word():
    probs = np.zeros((100, 8), dtype=np.float32)
    probs[:, 3] = 0.6
    probs[20:30, 5] = 0.9
    heard = [Word("a", 0.0, 0.2), Word("b", 0.2, 0.3), Word("c", 0.25, 0.25), Word("d", 0.2, 0.9), Word("e", 1.0, 1.2)]
    # 길이가 0 이어도 한 프레임은 보고, 확률이 없는 자리는 모름이다
    assert [w.speaker for w in loudest_speakers(heard, probs)] == [3, 5, 5, 3, None]
