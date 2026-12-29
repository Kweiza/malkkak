#!/usr/bin/env python3
"""Android 기기의 NPU 에서 encoder 조각만 돌리며 시간 · 메모리 · 온도를 잰다. 전사 전체는 transcribe_on_device.py.

  ADB_SERIAL=<기기> python3 scripts/npu/run_on_device.py <이름> <입력 폴더> <조각 목록> <결과 폴더> [-- mg-npu 옵션...]

<이름> 은 build_encoder.sh 가 만든 models/npu/<이름> 이다. 입력 폴더와 목록은 reference/npu/make_inputs.py 가 만든다.
라이브러리 · 문맥 바이너리 · 입력은 기기에 없거나 다를 때만 보낸다. --place 는 보내기만 한다. 환경변수와 끊겼을 때의 일은
on_device.py 에 있다.
"""

from __future__ import annotations

import argparse
import json
import shutil
import subprocess
from collections import defaultdict
from pathlib import Path
from statistics import median

from on_device import FOLDER, NOT_STARTED, Device, Disconnected, Run, contexts, keep_trying, print_conditions, print_samples, push_engine

APP_FILES = "/data/data/app.malgyeol.npuprobe/files"  # 시험 앱이 쓸 수 있는 자리. 끝나면 measure.sh 가 실행 폴더로 옮긴다
# 이보다 여유 메모리가 적으면 시작하지 않는다. 앞은 조각을 하나씩 올릴 때, 뒤는 모두 올려 둘 때(--keep-loaded)
NEED_MB = {False: 2500, True: 3500}
SAVED = "block8,block24,encoded"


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


def summarize(out: Path) -> None:
    print_conditions(out)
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
    print_samples(out)


def measure(device: Device, args: argparse.Namespace) -> int:
    parts = contexts(args.name)
    parts = [parts[int(index)] for index in args.parts.split(",")] if args.parts else parts
    run = Run(device, args.out)
    if not run.exists:
        items = args.items.read_text()
        push_engine(device, args.name, parts)
        push_inputs(device, args.inputs, items.split())
        if args.place:
            return 0
        shutil.rmtree(args.out / "saved", ignore_errors=True)  # 앞서 같은 이름으로 돌린 것과 섞이지 않게
        options = ["--input", f"{FOLDER}/inputs", "--items", f"@{run.folder}/items"]
        if not args.no_outputs:
            options += ["--output", f"{APP_FILES if args.app else run.folder}/saved", "--save", SAVED, "--rows-from", "mask"]
        options += [*args.options, *(f"{FOLDER}/{args.name}/{part.name}" for part in parts)]
        run.start("app" if args.app else "mg-npu", options, items, NEED_MB["--keep-loaded" in args.options])
    code = run.finish(None if args.no_outputs else lambda: pull_tensors(device, f"{run.folder}/saved", args.out / "saved"))
    print_conditions(args.out) if code == NOT_STARTED else summarize(args.out)
    return code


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
    keep_trying(lambda device: measure(device, args))


if __name__ == "__main__":
    main()
