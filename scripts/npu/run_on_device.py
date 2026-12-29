#!/usr/bin/env python3
"""Android 기기의 NPU 에서 encoder 조각을 돌리며 시간 · 메모리 · 온도를 잰다.

  ADB_SERIAL=<기기> python3 scripts/npu/run_on_device.py <이름> <입력 폴더> <조각 목록> <결과 폴더> [-- mg-npu 옵션...]

<이름> 은 build_encoder.sh 가 만든 models/npu/<이름> 이다. 입력 폴더와 목록은 reference/npu/make_inputs.py 가 만든다.
라이브러리 · 문맥 바이너리 · 입력은 기기에 없거나 다를 때만 보낸다. --place 는 보내기만 한다. 측정은 기기 안에서 연결과 무관하게 돈다
(measure.sh). 연결이 끊기면 몇 번 다시 해 보고, 그래도 안 되면 종료 코드 75 로 끝난다. 다시 붙은 뒤 같은 명령을
돌리면 도는 중인 측정은 기다리고 끝난 것은 결과를 가져온다.

DEVICE_LOCK=<폴더> 를 주면 파일을 다 보낸 뒤 그 폴더를 만들어 기기를 혼자 쓰고, 결과를 가져온 뒤 지운다. 끊긴 채 끝나면
기기에서 아직 돌 수 있으므로 남겨 둔다.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
from collections import defaultdict
from pathlib import Path
from statistics import median

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/asr"))
import push_model  # noqa: E402
from device import DISCONNECTED, Device, Disconnected  # noqa: E402

HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
OWNER = "mg-npu"
FOLDER = f"/data/local/tmp/malgyeol/{OWNER}"
APP_FILES = "/data/data/app.malgyeol.npuprobe/files"  # 시험 앱이 쓸 수 있는 자리. 끝나면 measure.sh 가 실행 폴더로 옮긴다
RESULTS = ["conditions.txt", "err.txt", "out.jsonl", "samples.tsv", "exit_code"]
NOT_STARTED = 3  # measure.sh 가 안전선 때문에 시작하지 않았을 때의 종료 코드. 앞의 두 파일만 있다
# 이보다 여유 메모리가 적으면 시작하지 않는다. 앞은 조각을 하나씩 올릴 때, 뒤는 모두 올려 둘 때(--keep-loaded)
NEED_MB = {False: 2500, True: 3500}
MEMORY_PATIENCE_SECONDS = int(os.environ.get("MEMORY_PATIENCE", "300"))
SAVED = "block8,block24,encoded"
ATTEMPTS = 20  # 끊겼을 때 다시 해 보는 횟수. 사이마다 10초 쉰다


def push_inputs(device: Device, inputs: Path, names: list[str]) -> None:
    there = set(device.shell(f"mkdir -p {FOLDER}/inputs; ls {FOLDER}/inputs").split())
    missing = [str(inputs / name) for name in names if name not in there]
    for begin in range(0, len(missing), 50):
        run = subprocess.run([*device.adb, "push", *missing[begin : begin + 50], f"{FOLDER}/inputs/"], capture_output=True, text=True, check=False)
        if run.returncode != 0:
            raise Disconnected(run.stderr.strip()[-300:])


def pull_tensors(device: Device, remote: str, into: Path) -> None:
    """음성 조각마다 따로 가져온다. 끊긴 뒤 다시 부르면 다 받은 조각은 건너뛴다."""
    into.mkdir(exist_ok=True)
    partial = into.with_name("partial")
    for item in device.shell(f"ls {remote}").split():
        if (into / item).exists():
            continue
        shutil.rmtree(partial, ignore_errors=True)
        pulled = subprocess.run([*device.adb, "pull", f"{remote}/{item}", str(partial)], capture_output=True, check=False)
        if pulled.returncode != 0:
            raise Disconnected(f"{item} 의 텐서를 가져오지 못했다")
        partial.rename(into / item)


def state(device: Device, run: str) -> str:
    """끝났으면 종료 코드, 도는 중이면 「도는중」, 아니면 「없음」."""
    alive = f"grep -q measure.sh /proc/$(cat {run}/pid 2>/dev/null || echo 0)/cmdline 2>/dev/null"
    return device.shell(f"if [ -f {run}/exit_code ]; then cat {run}/exit_code; elif {alive}; then echo 도는중; else echo 없음; fi")


def need_mb(args: argparse.Namespace) -> int:
    return NEED_MB["--keep-loaded" in args.options]


def wait_for_memory(device: Device, need: int) -> None:
    """사용자가 쓰는 폰이라 여유 메모리가 오르내린다. 넉넉해질 때까지 기다린다."""
    deadline = time.monotonic() + MEMORY_PATIENCE_SECONDS
    while True:
        available = int(device.shell("grep ^MemAvailable: /proc/meminfo | tr -dc 0-9")) // 1024
        if available >= need:
            return
        if time.monotonic() > deadline:
            sys.exit(f"여유 메모리가 {MEMORY_PATIENCE_SECONDS}초 동안 {need} MB 에 못 미친다(지금 {available} MB)")
        time.sleep(3)


def lock_folder() -> Path | None:
    return Path(os.environ["DEVICE_LOCK"]) if "DEVICE_LOCK" in os.environ else None


def is_mine(lock: Path) -> bool:
    owner = lock / "owner"
    return owner.exists() and owner.read_text().strip() == OWNER


def take_lock() -> None:
    if (lock := lock_folder()) is None:
        return
    try:
        lock.mkdir()
    except FileExistsError:
        if not is_mine(lock):
            sys.exit(f"다른 작업이 기기를 쓰고 있다: {lock}")
    (lock / "owner").write_text(OWNER + "\n")
    (lock / "measuring").write_text("속도를 재는 중\n")


def release_lock() -> None:
    if (lock := lock_folder()) is not None and is_mine(lock):
        for name in ("measuring", "owner"):
            (lock / name).unlink(missing_ok=True)
        lock.rmdir()


def summarize(out: Path) -> None:
    print((out / "conditions.txt").read_text().strip())
    print((out / "err.txt").read_text().strip()[-600:])
    events = [json.loads(line) for line in (out / "out.jsonl").read_text().splitlines()]
    spent = {kind: defaultdict(list) for kind in ("load", "run", "unload")}
    for event in events:
        if event["event"] in spent:
            spent[event["event"]][Path(event["graph"]).stem].append(event["ms"])
        elif event["event"] == "error":
            print("실패:", event["message"])
    for graph, times in spent["run"].items():
        load = spent["load"][graph]
        print(f"{graph}: 올리기 {len(load)}번 가운데값 {median(load):.0f} ms, 실행 {len(times)}번 가운데값 {median(times):.1f} ms (최대 {max(times):.1f})")
    items = len({event["item"] for event in events if event["event"] == "run"})
    if items:
        total = {kind: sum(map(sum, graphs.values())) / 1000 for kind, graphs in spent.items()}
        wall = events[-1]["at_s"] - events[0]["at_s"] + events[0]["ms"] / 1000
        print(
            f"음성 조각 {items}개: 올리기 {total['load']:.2f}초, 실행 {total['run']:.2f}초(조각마다 {total['run'] / items * 1000:.0f} ms), "
            f"내리기 {total['unload']:.2f}초, 파일 읽고 쓰기까지 처음부터 끝까지 {wall:.2f}초"
        )
    samples = [[float(cell or 0) for cell in line.split("\t")] for line in (out / "samples.tsv").read_text().splitlines()]
    if samples:
        available, rss, skin = [s[2] for s in samples], [s[1] for s in samples], [s[5] for s in samples]
        print(
            f"{samples[-1][0] - samples[0][0]:.1f}초, 표본 {len(samples)}개. 여유 메모리 {available[0]:.0f} -> 최저 {min(available):.0f} MB, "
            f"최고 RSS {max(rss):.0f} MB, 표면 {skin[0]:.1f} -> 최고 {max(skin):.1f}도, Thermal Status 최고 {max(s[4] for s in samples):.0f}"
        )


def place(device: Device, args: argparse.Namespace, parts: list[Path], names: list[str]) -> None:
    """큰 파일은 끊겨도 이어 보내는 push_model 로, 작은 것은 해시가 다를 때만 보낸다."""
    device.shell(f"mkdir -p {FOLDER}/lib {FOLDER}/{args.name}")
    for library in sorted((ROOT / "native/npu/build/device").iterdir()):
        device.push(library, f"{FOLDER}/lib/{library.name}")
    device.shell(f"chmod 755 {FOLDER}/lib/mg-npu")
    device.push(ROOT / "scripts/npu/measure.sh", f"{FOLDER}/measure.sh")
    for part in parts:
        device.push(part, f"{FOLDER}/{args.name}/{part.name}")
        push_model.place(device, part.with_name(f"{part.stem}_qnn.bin"), f"{FOLDER}/{args.name}")
    push_inputs(device, args.inputs, names)


def start(device: Device, args: argparse.Namespace, run: str, parts: list[Path]) -> None:
    device.shell(f"rm -rf {run}; mkdir -p {run}")
    device.push(args.items, f"{run}/items")
    graphs = " ".join(f"{FOLDER}/{args.name}/{part.name}" for part in parts)
    fixed = f"--input {FOLDER}/inputs --items @{run}/items"
    if not args.no_outputs:
        fixed += f" --output {APP_FILES if args.app else run}/saved --save {SAVED} --rows-from mask"
    where = "app" if args.app else f"{FOLDER}/lib"
    device.start(f"env NEED_MB={need_mb(args)} sh {FOLDER}/measure.sh {run} {where} {fixed} {' '.join(args.options)} {graphs}")
    for _ in range(10):  # measure.sh 가 자기 자리를 적을 때까지
        if state(device, run) != "없음":
            return
        time.sleep(1)


def measure(args: argparse.Namespace) -> int:
    """어디서 끊겨도 처음부터 다시 부르면 이어진다."""
    device = Device.from_env()
    contexts = HOME / "models/npu" / args.name
    parts = sorted(contexts.glob("part*_ctx.onnx"), key=lambda path: int(path.stem.split("_")[0][4:]))
    parts = [parts[int(index)] for index in args.parts.split(",")] if args.parts else parts
    run = f"{FOLDER}/runs/{args.out.name}"
    if state(device, run) == "없음":
        place(device, args, parts, [line for line in args.items.read_text().splitlines() if line])
        if args.place:
            return 0
        wait_for_memory(device, need_mb(args))
        take_lock()
        shutil.rmtree(args.out / "saved", ignore_errors=True)  # 앞서 같은 이름으로 돌린 것과 섞이지 않게
        start(device, args, run, parts)
    while (code := state(device, run)) == "도는중":
        time.sleep(1)
    if code == "없음":
        sys.exit("기기에서 측정이 흔적 없이 끝났다")

    args.out.mkdir(parents=True, exist_ok=True)
    results = RESULTS[:2] if int(code) == NOT_STARTED else RESULTS
    for name in results:
        device.pull(f"{run}/{name}", args.out / name)
    if int(code) == 0 and not args.no_outputs:
        pull_tensors(device, f"{run}/saved", args.out / "saved")
    device.shell(f"rm -r {run}")
    if int(code) == NOT_STARTED:
        print((args.out / "conditions.txt").read_text() + (args.out / "err.txt").read_text())
    else:
        summarize(args.out)
    return int(code)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("name")
    parser.add_argument("inputs", type=Path)
    parser.add_argument("items", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("options", nargs="*", help="-- 뒤에 mg-npu 옵션")
    parser.add_argument("--parts", help="이 조각만 돌린다(예: 0,1,2). 비우면 전부")
    parser.add_argument("--place", action="store_true", help="파일만 보내고 끝낸다. lock 을 잡지 않는다")
    parser.add_argument("--app", action="store_true", help="adb 셸 대신 미리 설치한 시험 앱(npuprobe.apk) 안에서 돌린다")
    parser.add_argument("--no-outputs", action="store_true", help="텐서를 가져오지 않는다")
    args = parser.parse_args()
    for attempt in range(ATTEMPTS):
        try:
            code = measure(args)
            break
        except Disconnected as error:
            print(f"연결이 끊겼다({attempt + 1}번째): {error}", file=sys.stderr)
            time.sleep(10)
        except BaseException:
            release_lock()
            raise
    else:
        sys.exit(DISCONNECTED)
    release_lock()
    sys.exit(code)


if __name__ == "__main__":
    main()
