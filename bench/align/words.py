"""정답과 엔진 결과를 같은 꼴(단어, 초 단위 시각, 화자)로 읽는다."""

from __future__ import annotations

import html
import json
import re
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Word:
    text: str
    start: float  # 초
    end: float
    speaker: str | int | None = None  # 정답은 이름, 결과는 화자 분리 엔진의 번호


_ELEMENT = re.compile(r"<w ([^>]*)>([^<]*)</w>")
_ATTRIBUTE = re.compile(r'([\w:]+)="([^"]*)"')


def load_ami_words(folder: Path, meeting: str) -> list[Word]:
    """AMI 사람 전사. 문장부호 항목은 버리고 시작 시각 순으로 돌려준다.

    화자 이름은 정답 RTTM 과 같은 '<회의>.<A~D>' 이다. 끝 시각은 다음 단어까지 늘어난 것이 많다.
    """
    words = []
    for path in sorted(Path(folder).glob(f"{meeting}.*.words.xml")):
        speaker = path.name.removesuffix(".words.xml")
        for attributes, text in _ELEMENT.findall(path.read_text(encoding="iso-8859-1")):
            values = dict(_ATTRIBUTE.findall(attributes))
            if values.get("punc") != "true":
                words.append(Word(html.unescape(text), float(values["starttime"]), float(values["endtime"]), speaker))
    if not words:
        raise ValueError(f"{folder}: {meeting} 의 단어 정답이 없다")
    return sorted(words, key=lambda word: (word.start, word.end))


def load_asr(path: Path) -> list[Word]:
    """mg-asr 가 녹음 하나에 쓴 결과. 단어 차례와 글을 그대로 둔다.

    한 조각이 출력 길이 한도에 걸린 결과(truncated)도 앱이 그대로 보여 주는 결과이므로 받는다.
    """
    result = json.loads(Path(path).read_text())
    if result["status"] not in ("ok", "truncated"):
        raise ValueError(f"{path}: 전사가 끝나지 않았다({result['status']})")
    return [Word(text, start / 1000, end / 1000) for text, start, end in result["words"]]
