"""기기에 모델 놓기. 가짜 adb 가 이 컴퓨터의 임시 폴더를 기기로 삼는다."""

import hashlib
import os
import re
import subprocess
import sys
from pathlib import Path

import pytest

SCRIPT = Path(__file__).resolve().parents[3] / "scripts/asr/push_model.py"
BLOCK = 16 << 20
SIZE = 3 * BLOCK + 12345

# 앞의 $FAIL_WRITES 번은 1 MB 만 쓰고 끊긴 것처럼 끝난다.
FAKE_ADB = """#!/bin/bash
shift 2
mode=$1; shift
echo "$mode $*" >>"$FAKE_LOG"
if [ "$mode" = push ]; then
    count=$(cat "$FAKE_LOG.pushes" 2>/dev/null || echo 0)
    echo $((count + 1)) >"$FAKE_LOG.pushes"
    if [ "$count" -lt "${FAIL_WRITES:-0}" ]; then head -c 1048576 "$1" >"$2"; echo "adb: error: closed" >&2; exit 1; fi
    exec cp "$1" "$2"
fi
exec sh -c "$*"
"""


@pytest.fixture
def setup(tmp_path):
    model = tmp_path / "pc" / "model.gguf"
    folder = tmp_path / "device"
    adb = tmp_path / "adb"
    model.parent.mkdir()
    folder.mkdir()
    model.write_bytes(os.urandom(SIZE))
    adb.write_text(FAKE_ADB)
    adb.chmod(0o755)

    def push(**env):
        log = tmp_path / "log"
        log.unlink(missing_ok=True)
        Path(f"{log}.pushes").unlink(missing_ok=True)
        run = subprocess.run(
            [sys.executable, str(SCRIPT), str(model), str(folder)],
            env={**os.environ, "ADB": str(adb), "ADB_SERIAL": "fake", "FAKE_LOG": str(log), "STALL_SECONDS": "20", **env},
            capture_output=True,
            text=True,
            check=False,
        )
        assert run.returncode == 0, run.stderr
        commands = log.read_text()
        assert not re.search(r"\brm [^\n]*model\.gguf(\s|;|$)", commands)  # 모델 자체는 지우지 않는다
        assert (folder / model.name).read_bytes() == model.read_bytes()
        digest = hashlib.sha256(model.read_bytes()).hexdigest()
        assert (folder / f"{model.name}.sha256").read_text().strip() == digest
        return commands.count("push ")

    return model.read_bytes(), folder / model.name, push


def test_sends_everything_once_and_then_nothing(setup):
    _, _, push = setup
    assert push() == 4
    assert push() == 0


def test_rewrites_only_the_broken_blocks(setup):
    data, remote, push = setup
    broken = bytearray(data)
    broken[BLOCK + 7] ^= 1
    broken[-1] ^= 1
    remote.write_bytes(broken)
    assert push() == 2


def test_resumes_a_truncated_file(setup):
    data, remote, push = setup
    remote.write_bytes(data[: 2 * BLOCK + 100])
    assert push() == 2


def test_repairs_a_file_with_a_repeated_piece(setup):
    """이어 붙이다 겹쳐 뒤가 밀리고 길어진 파일. 지난번에 실제로 났던 것으로 보이는 모양이다."""
    data, remote, push = setup
    remote.write_bytes(data[: BLOCK + 500] + data[BLOCK:])
    assert push() == 3


def test_survives_dropped_writes(setup):
    _, _, push = setup
    assert push(FAIL_WRITES="3") == 7


def test_cuts_only_the_extra_tail(setup):
    data, remote, push = setup
    remote.write_bytes(data + b"extra")
    assert push() == 0


def test_does_not_trust_a_matching_size(setup):
    data, remote, push = setup
    remote.write_bytes(bytes(len(data)))
    assert push() == 4
