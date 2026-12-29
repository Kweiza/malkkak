#!/usr/bin/env python3
"""앱에 파일로 설치할 「빠른 전사」 모델을 만든다. 문맥 바이너리를 정한 차례로 이어 붙인 파일 하나다.

  python3 scripts/npu/pack_context.py [<저장할 폴더>]     # 안 주면 models/npu

파일마다 scripts/npu/context.lock.json 의 SHA-256 과 견주고, 하나라도 다르면 만들지 않는다.
만들기만 하고 어디에도 올리지 않는다.
이미 폰에 낱개로 있으면 앞에 적힌 차례대로 cat 해도 같은 파일이 된다(끝에 그 명령을 적어 준다).
"""

import hashlib
import json
import os
import sys
from pathlib import Path

HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))


def main() -> None:
    lock = json.loads(Path(__file__).with_name("context.lock.json").read_text())
    folder = HOME / lock["dest"]
    out = Path(sys.argv[1] if len(sys.argv) > 1 else HOME / "models/npu") / lock["bundle"]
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
    draft.rename(out)
    print(f"{out}\n{out.stat().st_size:,} 바이트, SHA-256 {whole.hexdigest()}")
    print(f"폰에서: cat {' '.join(lock['files'])} > /sdcard/Download/{lock['bundle']}")


if __name__ == "__main__":
    main()
