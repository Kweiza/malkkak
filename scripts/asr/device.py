#!/usr/bin/env python3
"""adb 로 만나는 Android 기기. push_model.py, run_on_device.py, scripts/android/measure_app.py 가 함께 쓴다.

  ADB_SERIAL=<기기> python3 scripts/asr/device.py canary

canary 는 기기에서 2시간 도는 작은 명령을 띄우고, 앞서 띄운 것이 adbd 가 다시 켜진 뒤에도 살아 있는지 말한다.
무선 디버깅이 꺼지면 adbd 가 죽으며 그 자식을 함께 끝낼 수 있어, 긴 측정 앞에 확인한다.
"""

from __future__ import annotations

import hashlib
import os
import subprocess
import sys
import tempfile
from pathlib import Path

FOLDER = os.environ.get("DEVICE_DIR", "/data/local/tmp/malgyeol/mg-asr-engine")
DISCONNECTED = 75  # 이 종료 코드면 연결 문제다. 다시 붙은 뒤 같은 명령을 돌리면 이어진다


class Disconnected(Exception):
    pass


class Device:
    def __init__(self, adb: list[str]):
        self.adb = adb

    @classmethod
    def from_env(cls) -> Device:
        if "ADB_SERIAL" not in os.environ:
            sys.exit("ADB_SERIAL 에 기기를 준다")
        sdk = os.environ.get("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))
        return cls([os.environ.get("ADB", f"{sdk}/platform-tools/adb"), "-s", os.environ["ADB_SERIAL"]])

    def shell(self, command: str) -> str:
        """명령이 기기에서 끝까지 돌았을 때만 출력을 돌려준다."""
        done = "__끝__"
        run = subprocess.run(
            [*self.adb, "shell", f"{command}\necho {done}"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            check=False,
        )
        out, mark, _ = run.stdout.replace("\r", "").rpartition(done)
        if not mark:
            raise Disconnected(run.stderr.strip())
        return out.strip()

    def start(self, command: str) -> None:
        """연결과 떼어 놓고 띄운다."""
        self.shell(f"setsid nohup {command} >/dev/null 2>&1 </dev/null &")

    def size(self, path: str) -> int:
        return int(self.shell(f"[ ! -f {path} ] || wc -c <{path}") or 0)

    def hash(self, path: str) -> str:
        return self.shell(f"[ ! -f {path} ] || sha256sum {path}").partition(" ")[0]

    def push(self, local: Path, remote: str) -> None:
        """작은 파일. 이미 같으면 보내지 않는다."""
        if self.hash(remote) != hashlib.sha256(local.read_bytes()).hexdigest():
            self.push_bytes(local.read_bytes(), remote)

    def push_bytes(self, data: bytes, remote: str) -> None:
        # adb exec-in 은 기기가 다 쓰기 전에 끝난다. 그 뒤에 읽은 크기를 믿고 이어 붙이면 자료가 겹친다.
        # push 는 기기가 다 받은 뒤에 끝난다.
        with tempfile.NamedTemporaryFile() as file:
            file.write(data)
            file.flush()
            run = subprocess.run([*self.adb, "push", file.name, remote], capture_output=True, text=True, check=False)
        if run.returncode != 0:
            raise Disconnected(run.stderr.strip().splitlines()[-1] if run.stderr.strip() else "보내지 못했다")

    def pull(self, remote: str, local: Path) -> None:
        digest = self.hash(remote)
        subprocess.run([*self.adb, "pull", remote, str(local)], capture_output=True, check=False)
        if not local.exists() or hashlib.sha256(local.read_bytes()).hexdigest() != digest:
            raise Disconnected(f"{remote} 을 가져오지 못했다")


def lock_device(name: str) -> Path | None:
    """DEVICE_LOCK 폴더를 만들어 기기를 혼자 쓴다고 알린다. 이미 [name] 이 쥐고 있으면 그대로 이어 쓴다."""
    if "DEVICE_LOCK" not in os.environ:
        return None
    lock = Path(os.environ["DEVICE_LOCK"])
    owner = lock / "owner"
    try:
        lock.mkdir()
    except FileExistsError:
        if not owner.exists() or owner.read_text().strip() != name:
            sys.exit(f"다른 작업이 기기를 쓰고 있다: {lock}")
    owner.write_text(name + "\n")
    (lock / "measuring").write_text("속도를 재는 중\n")
    return lock


def unlock_device(lock: Path | None) -> None:
    if lock is not None:
        (lock / "measuring").unlink()
        (lock / "owner").unlink()
        lock.rmdir()


def canary(device: Device) -> str:
    folder = f"{FOLDER}/canary"
    beat = f"cd {folder}; pidof adbd >adbd; echo $$ >pid; n=0; while [ $n -lt 720 ]; do date +%s >beat; n=$((n + 1)); sleep 10; done"
    found = device.shell(f"cd {folder} 2>/dev/null && echo $(cat adbd) $(pidof adbd) $(cat pid) $(($(date +%s) - $(cat beat)))")
    said = "앞서 띄운 것이 없다"
    if found:
        before, now, pid, silent = found.split()
        alive = bool(device.shell(f"grep -l canary /proc/{pid}/cmdline 2>/dev/null"))
        said = f"adbd 가 {'그대로다' if before == now else '다시 켜졌다'}. 앞서 띄운 것은 " + (
            "살아 있다" if alive else f"끝났다(마지막 신호 {silent}초 전)"
        )
        if alive:
            return said
    device.shell(f"mkdir -p {folder}")
    device.push_bytes(beat.encode(), f"{folder}/canary.sh")
    device.start(f"sh {folder}/canary.sh")
    return said + ". 새로 띄웠다"


if __name__ == "__main__":
    if sys.argv[1:] != ["canary"]:
        sys.exit(__doc__)
    try:
        print(canary(Device.from_env()))
    except Disconnected as error:
        print(f"기기에 닿지 않는다: {error}", file=sys.stderr)
        sys.exit(DISCONNECTED)
