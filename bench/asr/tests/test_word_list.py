"""자주 쓰는 단어를 실제 사람 음성(FLEURS)에서. 모델은 「존슨은」 을 「존스는」 으로 적는다.

자료(scripts/asr/fetch_assets.py fleurs-ko-train-dev), 모델, 빌드한 mg-asr 가 없으면 건너뛴다.
"""

import pytest
from native_cli import transcribe

from runs import HOME

SPEECH = HOME / "datasets/fleurs-ko_kr/audio/train/8762850645102412784.wav"


@pytest.fixture
def listen(tmp_path):
    def run(*words, options=()):
        listed = tmp_path / "words.tsv"
        listed.write_text("".join(f"{word}\n" for word in words))
        extra = ["--words", listed] if words else []
        return transcribe("Q8_0", *options, *extra, audio=[SPEECH], needs=[SPEECH])[0]

    return run


@pytest.mark.parametrize("options", [("--style", "verbatim"), ("--style", "clean"), ("--language", "auto")], ids=" ".join)
def test_a_listed_name_replaces_what_was_misheard(listen, options):
    plain = listen(options=options)
    listed = listen("존슨", "보일러", options=options)
    (change,) = listed["changes"]
    assert (change["original"], change["text"], change["list_index"]) == ("존스는", "존슨은", 0)
    assert listed["text"].replace("존슨은", "존스는") == plain["text"]
    at = change["first_word"]
    assert listed["words"][at][0] == "존슨은" and plain["words"][at][0] == "존스는"
    assert (change["start_ms"], change["end_ms"]) == tuple(listed["words"][at][1:])


def test_a_word_the_model_cannot_write_changes_nothing(listen):
    """모르는 글자나 특수 토큰이 든 단어로 바꾸면 그 자리의 글이 사라지고 낱말 수가 어긋난다."""
    plain = listen()
    for word in ["<unk>존슨\t존슨", "<|endoftext|>존슨\t존슨", "존슨🙂\t존슨"]:
        listed = listen(word)
        assert not listed.get("changes")
        assert (listed["text"], listed["words"]) == (plain["text"], plain["words"])
