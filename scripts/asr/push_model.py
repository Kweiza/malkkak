#!/usr/bin/env python3
"""모델을 Android 기기에 놓고 SHA-256 을 맞춘다. 있는 파일은 지우지 않고 틀린 블록만 고친다.

  ADB_SERIAL=<기기> python3 scripts/asr/push_model.py 모델.gguf [기기 폴더]
  ADB_SERIAL=<기기> python3 scripts/asr/push_model.py --direct 모델.gguf

16 MB 블록마다 양쪽 해시를 견주어 다른 블록만 제자리에 다시 쓴다. 그래서 끊겨도, 도중에 멈춰도,
기기의 파일이 깨져 있어도 다시 돌리면 남은 것만 보낸다. 끝까지 맞은 파일 옆에만 .sha256 을 남긴다.

--direct 는 assets.lock.json 에 고정한 revision 의 공개 주소에서 기기가 먼저 받게 한다(토큰 없음).
PAUSE_WHEN="<명령>" 을 주면 그 명령이 성공하는 동안 쉰다(같은 기기에서 다른 측정이 돌 때).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
import time
from pathlib import Path

from device import DISCONNECTED, FOLDER, Device, Disconnected

BLOCK = 16 << 20
STALL_SECONDS = int(os.environ.get("STALL_SECONDS", "180"))
LOCK = Path(__file__).with_name("assets.lock.json")


def block_hashes(device: Device, path: str, blocks: list[int]) -> list[str]:
    numbers = " ".join(map(str, blocks))
    one = f"dd if={path} bs={BLOCK} skip=$i count=1 2>/dev/null | sha256sum"
    return [line.split()[0] for line in device.shell(f"for i in {numbers}; do {one}; done").splitlines()]


def write_block(device: Device, path: str, block: int, data: bytes) -> None:
    # 덧붙이지 않고 정해진 자리에 쓴다. 두 번 써도 같은 자리의 같은 값이다.
    device.push_bytes(data, f"{path}.part")
    device.shell(f"dd if={path}.part of={path} bs={BLOCK} seek={block} conv=notrunc 2>/dev/null; rm -f {path}.part")


def local_hashes(model: Path) -> tuple[list[str], str]:
    blocks, whole = [], hashlib.sha256()
    with model.open("rb") as file:
        while data := file.read(BLOCK):
            blocks.append(hashlib.sha256(data).hexdigest())
            whole.update(data)
    return blocks, whole.hexdigest()


def pause() -> None:
    command = os.environ.get("PAUSE_WHEN")
    while command and subprocess.run(["bash", "-c", command], check=False).returncode == 0:
        time.sleep(10)


def repair(device: Device, model: Path, path: str, expected: list[str]) -> int:
    """기기의 블록을 모두 맞추고, 보낸 블록 수를 돌려준다."""
    pending, sent, progress = list(range(len(expected))), 0, time.monotonic()
    size = model.stat().st_size
    with model.open("rb") as file:
        while pending:
            try:
                # 남는 꼬리가 있으면 마지막 블록의 해시가 끝내 맞지 않는다. 모델 길이 뒤만 자른다
                if device.size(path) > size:
                    device.shell(f"truncate -s {size} {path}")
                found = block_hashes(device, path, pending)
                wrong = [block for block, digest in zip(pending, found, strict=True) if digest != expected[block]]
                if len(wrong) < len(pending):
                    progress = time.monotonic()
                pending = wrong
                # 한 번에 조금씩 쓰고 확인해, 끊겼을 때 헛보내는 양을 줄인다
                for block in pending[:8]:
                    pause()
                    file.seek(block * BLOCK)
                    write_block(device, path, block, file.read(BLOCK))
                    sent += 1
            except Disconnected:
                time.sleep(5)
            if time.monotonic() - progress > STALL_SECONDS:
                raise Disconnected(f"{STALL_SECONDS}초 동안 나아가지 못했다. 남은 블록 {len(pending)}개")
    return sent


def public_url(digest: str) -> str:
    for asset in json.loads(LOCK.read_text()).values():
        for name, known in asset.get("files", {}).items():
            if known == digest:
                return f"{asset['url']}/resolve/{asset['revision']}/{name}"
    sys.exit("assets.lock.json 에 이 해시의 파일이 없어 직접 받게 할 수 없다")


def fetch_on_device(device: Device, path: str, url: str, size: int) -> None:
    """기기가 스스로 받는다. 무선이 끊겨도 계속되고, 받다 만 자리부터 잇는다."""
    # 망이 바뀌면(Wi-Fi 에서 이동통신으로) curl 은 끊긴 연결을 붙잡고 한없이 기다린다. 15초 동안
    # 10 KB/s 를 못 넘으면 스스로 끝내고 새 연결로 잇게 한다.
    curl = f"curl -sSfL --connect-timeout 15 --speed-limit 10240 --speed-time 15 -C - -o {path} {url}"
    script = f"""echo $$ >{path}.pid; n=0
until {curl} || [ $n -ge 60 ]; do n=$((n + 1)); sleep 3; done
rm -f {path}.pid
"""
    running = f"grep -l fetch.sh /proc/$(cat {path}.pid 2>/dev/null || echo 0)/cmdline 2>/dev/null"
    lost = 0.0
    while True:
        try:
            if device.size(path) >= size:
                return
            if not device.shell(running):
                device.push_bytes(script.encode(), f"{path}.fetch.sh")
                device.start(f"sh {path}.fetch.sh")
            lost = 0.0
        except Disconnected:
            lost = lost or time.monotonic()
            if time.monotonic() - lost > STALL_SECONDS:
                raise
        time.sleep(5)


def place(device: Device, model: Path, folder: str = FOLDER, direct: bool = False) -> str:
    """모델을 기기에 놓고 그 경로를 돌려준다. 이미 확인한 파일이면 아무것도 보내지 않는다."""
    path, size = f"{folder}/{model.name}", model.stat().st_size
    blocks, digest = local_hashes(model)
    device.shell(f"mkdir -p {folder}")
    have = device.size(path)
    if have == size and device.shell(f"cat {path}.sha256 2>/dev/null") == digest:
        return path
    print(f"기기에 {have:,} / {size:,} 바이트가 있다", file=sys.stderr)
    if direct and have < size:
        fetch_on_device(device, path, public_url(digest), size)
    sent = repair(device, model, path, blocks)
    found = device.hash(path)
    if found != digest:
        sys.exit(f"블록은 맞는데 전체 해시가 다르다(파일은 그대로 두었다): {found}")
    device.shell(f"echo {digest} >{path}.sha256; rm -f {path}.fetch.sh")
    print(f"확인: {model.name} {digest}, 다시 보낸 블록 {sent}/{len(blocks)}", file=sys.stderr)
    return path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("model", type=Path)
    parser.add_argument("folder", nargs="?", default=FOLDER)
    parser.add_argument("--direct", action="store_true")
    args = parser.parse_args()
    try:
        place(Device.from_env(), args.model, args.folder, args.direct)
    except Disconnected as error:
        print(f"연결이 끊겼다. 다시 붙은 뒤 같은 명령을 돌리면 이어진다: {error}", file=sys.stderr)
        sys.exit(DISCONNECTED)


if __name__ == "__main__":
    main()
