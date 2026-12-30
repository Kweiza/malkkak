#!/usr/bin/env python3
"""「빠른 전사」 모델 파일을 만들거나 받는다. 문맥 바이너리를 정한 차례로 이어 붙인 파일 하나다.

  python3 scripts/npu/pack_context.py [<저장할 폴더>]           # 만든다. 폴더를 안 주면 models/npu
  python3 scripts/npu/pack_context.py --fetch [<저장할 폴더>]   # 올려 둔 것을 받는다

자리와 SHA-256 은 scripts/npu/context.lock.json 에 있다. 하나라도 다르면 만들지 않는다.
만든 것은 공개 저장소(lock 의 url)에 올린 것과 바이트까지 같다. 새로 만들 때의 차례는 docs/MODEL_SETUP.md 의 「고정한 판을 바꿀 때」에 있다.
이미 폰에 낱개로 있으면 앞에 적힌 차례대로 cat 해도 같은 파일이 된다(끝에 그 명령을 적어 준다).
"""

import argparse
import hashlib
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "asr"))
from fetch_assets import ROOT, fetch_file  # noqa: E402


def pack(lock: dict, out: Path) -> None:
    folder = ROOT / lock["dest"]
    draft, whole = out.with_suffix(".part"), hashlib.sha256()
    with draft.open("wb") as bundle:
        for name, expected in lock["files"].items():
            digest = hashlib.sha256()
            with (folder / name).open("rb") as file:
                while data := file.read(8 << 20):
                    digest.update(data)
                    whole.update(data)
                    bundle.write(data)
            if digest.hexdigest() != expected:
                draft.unlink()
                raise SystemExit(f"SHA-256 이 다르다: {folder / name}")
    if whole.hexdigest() != lock["bundle"]["sha256"]:
        draft.unlink()
        raise SystemExit(f"이어 붙인 것의 SHA-256 이 다르다: {whole.hexdigest()}")
    draft.rename(out)
    print(f"{out}\n{out.stat().st_size:,} 바이트, SHA-256 {whole.hexdigest()}")
    print(f"폰에서: cat {' '.join(lock['files'])} > /sdcard/Download/{out.name}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", nargs="?", type=Path, default=ROOT / "models/npu")
    parser.add_argument("--fetch", action="store_true")
    args = parser.parse_args()
    lock = json.loads(Path(__file__).with_name("context.lock.json").read_text())
    out = args.folder / lock["bundle"]["name"]
    if args.fetch:
        return 0 if fetch_file(f"{lock['url']}/resolve/{lock['revision']}/{out.name}", out, lock["bundle"]["sha256"], False) else 1
    pack(lock, out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
