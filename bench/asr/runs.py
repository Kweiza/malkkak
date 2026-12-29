"""전사 결과 JSONL 과 FLEURS 정답을 읽는다."""

from __future__ import annotations

import json
import os
from dataclasses import dataclass
from pathlib import Path

HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
FLEURS = HOME / "datasets/fleurs-ko_kr"


@dataclass(frozen=True)
class Word:
    text: str
    start_ms: int
    end_ms: int


@dataclass(frozen=True)
class Transcript:
    file: str
    text: str
    words: list[Word]
    record: dict


def load_run(path: str | Path) -> dict[str, Transcript]:
    """파일 이름(폴더 제외)으로 찾는 결과. 끝까지 못 간 전사가 섞여 있으면 멈춘다."""
    out = {}
    for line in Path(path).read_text().splitlines():
        record = json.loads(line)
        if record["status"] != "ok":
            raise ValueError(f"{path}: {record['file']} 의 상태가 {record['status']}")
        name = Path(record["file"]).name
        out[name] = Transcript(name, record["text"], [Word(*word) for word in record["words"]], record)
    return out


@dataclass(frozen=True)
class Utterance:
    file: str
    sentence_id: str
    text: str
    samples: int


def _unquote(field: str) -> str:
    """TSV 를 CSV 규칙으로 쓴 줄이 섞여 있다: 바깥 따옴표를 벗기고 "" 를 " 로."""
    if len(field) >= 2 and field.startswith('"') and field.endswith('"'):
        field = field[1:-1]
    return field.replace('""', '"')


def load_fleurs(split: str = "test") -> list[Utterance]:
    rows = [line.split("\t") for line in (FLEURS / f"{split}.tsv").read_text().splitlines()]
    return [Utterance(row[1], row[0], _unquote(row[2]), int(row[5])) for row in rows]


def fleurs_audio(utterance: Utterance, split: str = "test") -> Path:
    return FLEURS / "audio" / split / utterance.file
