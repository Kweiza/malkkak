"""native/align 의 C ABI 를 그대로 부른다. 앱과 같은 라이브러리로 평가하려는 것이라 계산은 여기에 없다."""

from __future__ import annotations

import ctypes as c
from dataclasses import dataclass, replace
from pathlib import Path

import numpy as np

from words import Word

BUILD = Path(__file__).resolve().parents[2] / "native/align/build/pc"


class _Word(c.Structure):
    _fields_ = [("text", c.c_char_p), ("start_ms", c.c_int64), ("end_ms", c.c_int64)]


class Config(c.Structure):
    _fields_ = [
        ("n_speakers", c.c_int32),
        ("frame_us", c.c_int32),
        ("active_probability", c.c_float),
        ("silence_break_ms", c.c_int32),
        ("activity_floor", c.c_float),
        ("switch_cost", c.c_float),
        ("reply_focus", c.c_float),
        ("context_ms", c.c_int32),
        ("uncertain_below", c.c_float),
        ("overlap_share", c.c_float),
        ("utterance_gap_ms", c.c_int32),
    ]


class _WordSpeaker(c.Structure):
    _fields_ = [
        ("speaker", c.c_int32),
        ("confidence", c.c_float),
        ("uncertain", c.c_int32),
        ("overlapped", c.c_int32),
        ("other_speaker", c.c_int32),
    ]


class _Utterance(c.Structure):
    _fields_ = [
        ("speaker", c.c_int32),
        ("first_word", c.c_int32),
        ("word_count", c.c_int32),
        ("uncertain_words", c.c_int32),
        ("overlapped_words", c.c_int32),
        ("start_ms", c.c_int64),
        ("end_ms", c.c_int64),
    ]


@dataclass(frozen=True)
class AttributedWord:
    word: Word  # speaker 에 정해진 번호가 들어 있다. 모르면 None
    confidence: float
    uncertain: bool
    overlapped: bool
    other_speaker: int | None


@dataclass(frozen=True)
class Utterance:
    speaker: int | None
    first_word: int
    word_count: int
    start: float
    end: float


@dataclass(frozen=True)
class Attribution:
    words: list[AttributedWord]
    utterances: list[Utterance]


def _load() -> c.CDLL:
    for name in ("libmalgyeol_align.dylib", "libmalgyeol_align.so"):
        if (BUILD / name).exists():
            lib = c.CDLL(str(BUILD / name))
            break
    else:
        raise FileNotFoundError(f"{BUILD} 에 라이브러리가 없다. scripts/align/test.sh 가 만든다")
    lib.mg_align_status_name.restype = c.c_char_p
    lib.mg_align_default_config.argtypes = [c.POINTER(Config)]
    lib.mg_align_default_config.restype = None
    lib.mg_align_open.argtypes = [c.POINTER(Config), c.POINTER(_Word), c.c_size_t, c.POINTER(c.c_void_p)]
    lib.mg_align_close.argtypes = [c.c_void_p]
    lib.mg_align_close.restype = None
    lib.mg_align_push_frames.argtypes = [c.c_void_p, c.c_int64, c.POINTER(c.c_float), c.c_size_t]
    lib.mg_align_finish.argtypes = [c.c_void_p, c.POINTER(c.c_void_p)]
    lib.mg_align_result_word_count.argtypes = [c.c_void_p]
    lib.mg_align_result_word_count.restype = c.c_size_t
    lib.mg_align_result_word.argtypes = [c.c_void_p, c.c_size_t]
    lib.mg_align_result_word.restype = c.POINTER(_WordSpeaker)
    lib.mg_align_result_utterance_count.argtypes = [c.c_void_p]
    lib.mg_align_result_utterance_count.restype = c.c_size_t
    lib.mg_align_result_utterance.argtypes = [c.c_void_p, c.c_size_t]
    lib.mg_align_result_utterance.restype = c.POINTER(_Utterance)
    lib.mg_align_result_free.argtypes = [c.c_void_p]
    lib.mg_align_result_free.restype = None
    return lib


_lib = None


def library() -> c.CDLL:
    global _lib
    if _lib is None:
        _lib = _load()
    return _lib


def default_config(**changes) -> Config:
    config = Config()
    library().mg_align_default_config(c.byref(config))
    for name, value in changes.items():
        if name not in dict(Config._fields_):
            raise ValueError(f"모르는 값: {name}")
        setattr(config, name, value)
    return config


def _check(status: int) -> None:
    if status != 0:
        raise RuntimeError(library().mg_align_status_name(status).decode())


def _known(speaker: int) -> int | None:
    return speaker if speaker >= 0 else None


def attribute(words: list[Word], probs: np.ndarray, config: Config | None = None, chunk_frames: int = 3000) -> Attribution:
    """probs: 프레임 x 화자. 앱처럼 조각으로 나눠 넣는다."""
    lib = library()
    config = config or default_config()
    probs = np.ascontiguousarray(probs, dtype=np.float32)
    if probs.ndim != 2 or probs.shape[1] != config.n_speakers:
        raise ValueError(f"확률의 꼴이 다르다: {probs.shape}")
    native = (_Word * len(words))(
        *(_Word(word.text.encode(), round(word.start * 1000), round(word.end * 1000)) for word in words)
    )
    session, result = c.c_void_p(), c.c_void_p()
    _check(lib.mg_align_open(c.byref(config), native, len(words), c.byref(session)))
    try:
        for first in range(0, len(probs), chunk_frames):
            chunk = probs[first : first + chunk_frames]
            _check(lib.mg_align_push_frames(session, first, chunk.ctypes.data_as(c.POINTER(c.c_float)), len(chunk)))
        _check(lib.mg_align_finish(session, c.byref(result)))
    finally:
        lib.mg_align_close(session)
    try:
        out = []
        for i in range(lib.mg_align_result_word_count(result)):
            w = lib.mg_align_result_word(result, i).contents
            out.append(
                AttributedWord(
                    replace(words[i], speaker=_known(w.speaker)),
                    w.confidence,
                    bool(w.uncertain),
                    bool(w.overlapped),
                    _known(w.other_speaker),
                )
            )
        utterances = []
        for i in range(lib.mg_align_result_utterance_count(result)):
            u = lib.mg_align_result_utterance(result, i).contents
            utterances.append(Utterance(_known(u.speaker), u.first_word, u.word_count, u.start_ms / 1000, u.end_ms / 1000))
        return Attribution(out, utterances)
    finally:
        lib.mg_align_result_free(result)
