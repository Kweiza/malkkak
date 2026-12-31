"""기기에서 NPU 를 쓰는 측정 하나를 끝까지 이끈다. run_on_device.py(encoder 만)와 transcribe_on_device.py(전사 전체)가 함께 쓴다.

측정은 기기 안에서 연결과 무관하게 돈다(measure.sh). 연결이 끊기면 몇 번 다시 해 보고, 그래도 안 되면 종료 코드 75 로
끝난다. 다시 붙은 뒤 같은 명령을 돌리면 도는 중인 측정은 기다리고 끝난 것은 결과를 가져온다.

환경변수
  ADB_SERIAL       기기
  DEVICE_OWNER     기기에서 쓰는 폴더의 이름이자 lock 에 적는 이름(기본 mg-npu)
  DEVICE_LOCK      파일을 다 보낸 뒤 이 폴더를 만들어 기기를 혼자 쓰고, 결과를 가져온 뒤 지운다. 끊긴 채 끝나면 기기에서 아직
                   돌 수 있으므로 남겨 둔다
  MEMORY_PATIENCE  여유 메모리가 넉넉해질 때까지 기다리는 초(기본 300)
"""

from __future__ import annotations

import os
import shlex
import sys
import time
from collections.abc import Callable
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/asr"))
import push_model  # noqa: E402
from device import DISCONNECTED, Device, Disconnected, lock_device, unlock_device  # noqa: E402

HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
OWNER = os.environ.get("DEVICE_OWNER", "mg-npu")
FOLDER = f"/data/local/tmp/malgyeol/{OWNER}"
LIBRARIES = f"{FOLDER}/lib"
RESULTS = ["conditions.txt", "err.txt", "out.jsonl", "samples.tsv", "exit_code"]
NOT_STARTED = 3  # measure.sh 가 안전선 때문에 시작하지 않았을 때의 종료 코드. 앞의 두 파일만 있다
ATTEMPTS = 20  # 끊겼을 때 다시 해 보는 횟수. 사이마다 10초 쉰다


def contexts(name: str) -> list[Path]:
    """models/npu/<이름> 의 문맥 바이너리 조각. 번호 차례다."""
    return sorted((HOME / "models/npu" / name).glob("part*_ctx.onnx"), key=lambda path: int(path.stem.split("_")[0][4:]))


def push_engine(device: Device, name: str, parts: list[Path]) -> None:
    """라이브러리와 도구는 해시가 다를 때만, 큰 문맥 바이너리는 끊겨도 이어 보내는 push_model 로 보낸다."""
    device.shell(f"mkdir -p {LIBRARIES} {FOLDER}/{name}")
    for file in sorted((ROOT / "native/npu/build/device").iterdir()):
        device.push(file, f"{LIBRARIES}/{file.name}")
        if "." not in file.name:  # 실행 파일
            device.shell(f"chmod 755 {LIBRARIES}/{file.name}")
    for script in ("npu/measure.sh", "asr/device_state.sh"):
        device.push(ROOT / "scripts" / script, f"{FOLDER}/{Path(script).name}")
    for part in parts:
        device.push(part, f"{FOLDER}/{name}/{part.name}")
        push_model.place(device, part.with_name(f"{part.stem}_qnn.bin"), f"{FOLDER}/{name}")


def _release_lock() -> None:
    """자기 lock 만 지운다. 잡기 전에 멈췄으면 남의 것이거나 없다."""
    owner = Path(os.environ.get("DEVICE_LOCK", "")) / "owner"
    if "DEVICE_LOCK" in os.environ and owner.exists() and owner.read_text().strip() == OWNER:
        unlock_device(owner.parent)


class Run:
    """기기에서 도는 측정 하나. 결과 폴더의 이름이 기기 쪽 실행 폴더의 이름이다."""

    def __init__(self, device: Device, out: Path) -> None:
        self.device, self.out = device, out
        self.folder = f"{FOLDER}/runs/{out.name}"

    def _state(self) -> str:
        """끝났으면 종료 코드, 도는 중이면 「도는중」, 아니면 「없음」."""
        alive = f"grep -q measure.sh /proc/$(cat {self.folder}/pid 2>/dev/null || echo 0)/cmdline 2>/dev/null"
        # measure.sh 는 exit_code 를 쓰고 나서 pid 를 지운다. 거꾸로 물으면 그 사이에 끝난 것을 「없음」으로 읽는다
        return self.device.shell(f"if {alive}; then echo 도는중; elif [ -f {self.folder}/exit_code ]; then cat {self.folder}/exit_code; else echo 없음; fi")

    @property
    def exists(self) -> bool:
        return self._state() != "없음"

    def _wait_for_memory(self, need_mb: int) -> None:
        """사용자가 쓰는 폰이라 여유 메모리가 오르내린다. 넉넉해질 때까지 기다린다."""
        patience = int(os.environ.get("MEMORY_PATIENCE", "300"))
        deadline = time.monotonic() + patience
        print(f"시작하는 여유 메모리 기준 {need_mb} MB", flush=True)
        while (available := int(self.device.shell("grep ^MemAvailable: /proc/meminfo | tr -dc 0-9")) // 1024) < need_mb:
            if time.monotonic() > deadline:
                sys.exit(f"여유 메모리가 {patience}초 동안 {need_mb} MB 에 못 미친다(지금 {available} MB)")
            time.sleep(3)

    def start(self, tool: str, options: list[str], items: str, need_mb: int) -> None:
        """items 는 실행 폴더에 「items」 로 놓을 글. tool 은 LIBRARIES 의 실행 파일이나 「app」."""
        self._wait_for_memory(need_mb)
        lock_device(OWNER)
        self.device.shell(f"rm -rf {self.folder}; mkdir -p {self.folder}")
        self.device.push_bytes(items.encode(), f"{self.folder}/items")
        self.device.start(f"env NEED_MB={need_mb} sh {FOLDER}/measure.sh {self.folder} {LIBRARIES} {tool} {shlex.join(options)}")
        for _ in range(10):  # measure.sh 가 자기 자리를 적을 때까지
            if self.exists:
                return
            time.sleep(1)

    def finish(self, collect_more: Callable[[], None] | None = None) -> int:
        """끝날 때까지 기다렸다가 결과를 가져오고 기기에서 지운다. 종료 코드를 돌려준다."""
        while (state := self._state()) == "도는중":
            time.sleep(1)
        if state == "없음":
            sys.exit("기기에서 측정이 흔적 없이 끝났다")
        code = int(state)
        self.out.mkdir(parents=True, exist_ok=True)
        for name in RESULTS[:2] if code == NOT_STARTED else RESULTS:
            self.device.pull(f"{self.folder}/{name}", self.out / name)
        if code == 0 and collect_more is not None:
            collect_more()
        self.device.shell(f"rm -r {self.folder}")
        return code


def print_conditions(out: Path) -> None:
    print((out / "conditions.txt").read_text().strip())
    print((out / "err.txt").read_text().replace("\r", "\n").strip()[-600:])


def print_samples(out: Path) -> None:
    samples = [[float(cell or 0) for cell in line.split("\t")] for line in (out / "samples.tsv").read_text().splitlines()]
    if samples:
        available, rss, skin, free, anon = ([s[column] for s in samples] for column in (2, 1, 5, 6, 8))
        print(
            f"{samples[-1][0] - samples[0][0]:.1f}초, 표본 {len(samples)}개. 여유 메모리 {available[0]:.0f} -> 최저 {min(available):.0f} MB, "
            f"빈 메모리 최저 {min(free):.0f} MB, 최고 RSS {max(rss):.0f} MB(익명 최고 {max(anon):.0f} MB), 표면 {skin[0]:.1f} -> 최고 {max(skin):.1f}도, Thermal Status 최고 {max(s[4] for s in samples):.0f}"
        )


def keep_trying(measure: Callable[[Device], int]) -> None:
    """measure 는 어디서 끊겨도 처음부터 다시 부르면 이어져야 한다."""
    for attempt in range(ATTEMPTS):
        try:
            code = measure(Device.from_env())
            break
        except Disconnected as error:
            print(f"연결이 끊겼다({attempt + 1}번째): {error}", file=sys.stderr)
            time.sleep(10)
        except BaseException:
            _release_lock()
            raise
    else:
        sys.exit(DISCONNECTED)
    _release_lock()
    sys.exit(code)
