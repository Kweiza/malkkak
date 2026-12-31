#!/usr/bin/env python3
"""칩마다 하나인 「빠른 전사」 모델 파일을 만들거나 받는다. 문맥 바이너리를 정한 차례로 이어 붙인 파일이다.

  python3 scripts/npu/pack_context.py <칩> [<저장할 폴더>]           # 만든다. 폴더를 안 주면 models/npu
  python3 scripts/npu/pack_context.py <칩> --pin [<저장할 폴더>]     # 새로 컴파일한 것을 만들고 그 SHA-256 을 목록에 적는다
  python3 scripts/npu/pack_context.py <칩> --fetch [<저장할 폴더>]   # 올려 둔 것을 받는다

칩은 SM8650 처럼 적는다. 자리와 SHA-256 은 scripts/npu/context.lock.json 에 있고, 하나라도 다르면 만들지 않는다.
만든 것은 공개 저장소(목록의 url)에 올린 것과 바이트까지 같다. 새로 만들 때의 차례는 docs/MODEL_SETUP.md 의 「고정한 판을 바꿀 때」에 있다.
이미 폰에 낱개로 있으면 앞에 적힌 차례대로 cat 해도 같은 파일이 된다(끝에 그 명령을 적어 준다).
"""

import argparse
import hashlib
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "asr"))
from fetch_assets import ROOT, fetch_file  # noqa: E402

LOCK = Path(__file__).with_name("context.lock.json")


def contexts(folder: Path) -> list[Path]:
    """앱이 나눠 두는 차례대로. 조각마다 그래프 다음에 문맥 바이너리다."""
    graphs = [folder / f"part{index}_ctx.onnx" for index in range(len(list(folder.glob("part*_ctx.onnx"))))]
    if not graphs:
        raise SystemExit(f"문맥 바이너리가 없다: {folder}")
    return [path for graph in graphs for path in (graph, graph.with_name(f"{graph.stem}_qnn.bin"))]


def join(paths: list[Path], out: Path) -> tuple[dict[str, str], str]:
    """이어 붙이면서 파일마다의 SHA-256 과 전체의 것을 구한다."""
    files, whole = {}, hashlib.sha256()
    with out.open("wb") as bundle:
        for path in paths:
            digest = hashlib.sha256()
            with path.open("rb") as file:
                while data := file.read(8 << 20):
                    digest.update(data)
                    whole.update(data)
                    bundle.write(data)
            files[path.name] = digest.hexdigest()
    return files, whole.hexdigest()


def pack(chip: dict, out: Path, pin: bool) -> None:
    folder, draft = ROOT / chip["dest"], out.with_suffix(".part")
    files, whole = join(contexts(folder) if pin else [folder / name for name in chip["files"]], draft)
    if pin:
        # 내용이 바뀌었으면 올려 둔 것도, 휴대폰에서 재 본 것도 아니다. 다시 올려 새 revision 을 적기 전에는 앱의 목록에 넣지 않는다
        if chip.get("files") != files:
            chip.update(revision=None, measured=False)
        chip.update(bundle={"name": out.name, "sha256": whole}, files=files)
    elif (files, whole) != (chip["files"], chip["bundle"]["sha256"]):
        draft.unlink()
        wrong = [name for name, sha256 in files.items() if sha256 != chip["files"][name]]
        raise SystemExit(f"SHA-256 이 다르다: {', '.join(wrong) or f'이어 붙인 것 {whole}'}")
    draft.rename(out)
    print(f"{out}\n{out.stat().st_size:,} 바이트, SHA-256 {whole}")
    print(f"폰에서: cat {' '.join(files)} > /sdcard/Download/{out.name}")


def main() -> int:
    lock = json.loads(LOCK.read_text())
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("chip", choices=lock["chips"])
    parser.add_argument("folder", nargs="?", type=Path, default=ROOT / "models/npu")
    how = parser.add_mutually_exclusive_group()
    how.add_argument("--fetch", action="store_true")
    how.add_argument("--pin", action="store_true")
    args = parser.parse_args()
    chip = lock["chips"][args.chip]
    out = args.folder / f"{chip['url'].rsplit('/', 1)[1]}.bin"
    if args.fetch:
        if chip["revision"] is None:
            raise SystemExit(f"아직 올리지 않았다: {chip['url']}")
        return 0 if fetch_file(f"{chip['url']}/resolve/{chip['revision']}/{out.name}", out, chip["bundle"]["sha256"], False) else 1
    pack(chip, out, args.pin)
    if args.pin:
        LOCK.write_text(json.dumps(lock, indent=2, ensure_ascii=False) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
