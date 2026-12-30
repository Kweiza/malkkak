#!/usr/bin/env python3
"""앱이 설치할 모델의 목록과 블록 해시를 만든다.

  ~/Developments/malgyeol/third_party/venv-diar/bin/python scripts/models/make_catalog.py

revision 과 SHA-256 은 scripts/asr, scripts/diar 의 assets.lock.json 과 scripts/npu/context.lock.json 에서만 가져온다.
여기서 새로 정하지 않는다.
NPU 의 문맥 바이너리는 여러 파일이다. 차례로 이어 붙인 것 하나를 고정하고, 기기가 받으면서 다시 나눈다.
그 파일을 만드는 것은 scripts/npu/pack_context.py 다. 올린 파일의 SHA-256 과 다르면 아무것도 쓰지 않는다.
화자 분리 엔진이 읽는 GGUF 는 공개 배포본이 없다. 그래서 공식 .nemo 의 어느 바이트를 어디로 옮기면
convert_gguf.py 의 결과와 바이트까지 같아지는지(조립법)를 적고, 기기가 그대로 옮긴다.
조립한 결과가 PC 에서 정확도를 잰 GGUF 와 다르면 아무것도 쓰지 않고 멈춘다.
"""

import base64
import collections
import hashlib
import io
import json
import os
import pickle
import struct
import sys
import tarfile
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from gguf import GGUFReader

REPO = Path(__file__).resolve().parents[2]
HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
OUT = REPO / "core/modelmanager/src/main/resources/models"
BLOCK = 8 << 20

sys.path.insert(0, str(REPO / "scripts/diar"))
from convert_gguf import tensor_map  # noqa: E402


def pinned(paths: list[Path], name: str, expected: list[str] | None = None) -> dict:
    """차례로 이어 붙인 것의 크기, 전체 해시, 블록 해시. 파일마다 고정한 해시와 다르면 멈춘다."""
    whole, blocks, rest = hashlib.sha256(), [], b""
    for path, sha in zip(paths, expected or [None] * len(paths), strict=True):
        own = hashlib.sha256()
        with path.open("rb") as file:
            while data := file.read(BLOCK - len(rest)):
                own.update(data)
                whole.update(data)
                rest += data
                if len(rest) == BLOCK:
                    blocks.append(hashlib.sha256(rest).hexdigest())
                    rest = b""
        if sha and own.hexdigest() != sha:
            raise SystemExit(f"SHA-256 이 다르다: {path}")
    if rest:
        blocks.append(hashlib.sha256(rest).hexdigest())
    return {
        "name": name,
        "size": sum(path.stat().st_size for path in paths),
        "sha256": whole.hexdigest(),
        "blockSize": BLOCK,
        "blocks": "".join(blocks),
    }


class Slice(io.RawIOBase):
    """큰 파일의 한 구간을 파일처럼 읽는다. tar 안의 zip 을 풀지 않고 연다."""

    def __init__(self, file, start: int, size: int):
        self.file, self.start, self.size, self.at = file, start, size, 0

    def readable(self):
        return True

    def seekable(self):
        return True

    def tell(self):
        return self.at

    def seek(self, offset, whence=0):
        self.at = offset + {0: 0, 1: self.at, 2: self.size}[whence]
        return self.at

    def readinto(self, buffer):
        self.file.seek(self.start + self.at)
        data = self.file.read(min(len(buffer), self.size - self.at))
        buffer[: len(data)] = data
        self.at += len(data)
        return len(data)


class StorageUnpickler(pickle.Unpickler):
    """torch 를 부르지 않고 텐서마다 (저장소, 시작, 모양, 보폭) 만 읽는다."""

    def find_class(self, module, name):
        if name == "_rebuild_tensor_v2":
            return lambda storage, offset, size, stride, *_: (storage[2], offset, tuple(size), tuple(stride))
        if (module, name) == ("collections", "OrderedDict"):
            return collections.OrderedDict
        if module == "torch" and name == "BFloat16Storage":
            return name
        raise SystemExit(f"체크포인트에 모르는 것이 있다: {module}.{name}")

    def persistent_load(self, pid):
        if pid[1] != "BFloat16Storage":
            raise SystemExit(f"bf16 이 아닌 저장소: {pid[1]}")
        return pid


def nemo_tensors(path: Path) -> dict[str, tuple[int, int, tuple]]:
    """텐서 이름 -> (.nemo 안의 자리, 바이트 수, 모양). 모두 압축 없이 이어진 bf16 이어야 한다."""
    with tarfile.open(path) as tar:
        member = next(m for m in tar.getmembers() if m.name.endswith("model_weights.ckpt"))
    with path.open("rb") as file:
        archive = zipfile.ZipFile(io.BufferedReader(Slice(file, member.offset_data, member.size)))
        places = {}
        for entry in archive.infolist():
            file.seek(member.offset_data + entry.header_offset + 26)
            name_size, extra_size = struct.unpack("<HH", file.read(4))
            if entry.compress_type != zipfile.ZIP_STORED:
                raise SystemExit(f"압축된 조각이 있다: {entry.filename}")
            start = member.offset_data + entry.header_offset + 30 + name_size + extra_size
            places[entry.filename.split("/", 1)[1]] = (start, entry.file_size)
        state = StorageUnpickler(io.BytesIO(archive.read(next(n for n in archive.namelist() if n.endswith("/data.pkl"))))).load()
        result = {}
        for name, (storage, offset, shape, stride) in state.items():
            count = 1
            for size, step in zip(reversed(shape), reversed(stride), strict=True):
                if size != 1 and step != count:
                    raise SystemExit(f"이어지지 않은 텐서: {name}")
                count *= size
            result[name] = (places[f"data/{storage}"][0] + offset * 2, count * 2, shape)
        return result


def recipe(nemo: Path, gguf: Path) -> list[dict]:
    source, tensors = nemo_tensors(nemo), {t.name: t for t in GGUFReader(gguf).tensors}
    names = {name: origin for name, origin, _ in tensor_map(len(tensors)) if name in tensors}
    if names.keys() != tensors.keys():
        raise SystemExit(f"짝이 없는 텐서: {tensors.keys() ^ names.keys()}")
    steps, at = [], 0
    with gguf.open("rb") as file:

        def literal(until: int) -> None:
            nonlocal at
            if until > at:
                file.seek(at)
                steps.append({"bytes": base64.b64encode(file.read(until - at)).decode()})
                at = until

        for tensor in sorted(tensors.values(), key=lambda t: t.data_offset):
            literal(int(tensor.data_offset))
            start, size, shape = source[names[tensor.name]]
            if size != tensor.n_bytes:
                raise SystemExit(f"크기가 다르다: {tensor.name}")
            step = {"from": start, "count": size}
            if tensor.name == "head.upsample.weight":
                step["swap"] = list(shape)  # convert_gguf.py 처럼 뒤의 두 축을 바꾼다
            steps.append(step)
            at += size
        literal(gguf.stat().st_size)
    return steps


def assemble(steps: list[dict], nemo: Path) -> str:
    """기기가 할 일을 PC 에서 그대로 해 보고 결과의 SHA-256 을 돌려준다."""
    digest = hashlib.sha256()
    with nemo.open("rb") as file:
        for step in steps:
            if "bytes" in step:
                digest.update(base64.b64decode(step["bytes"]))
                continue
            file.seek(step["from"])
            data = file.read(step["count"])
            if "swap" in step:
                outer, rows, columns = step["swap"]
                part = rows * columns * 2
                data = b"".join(
                    data[o * part + (row * columns + column) * 2 :][:2]
                    for o in range(outer)
                    for column in range(columns)
                    for row in range(rows)
                )
            digest.update(data)
    return digest.hexdigest()


def main() -> None:
    asr = json.loads((REPO / "scripts/asr/assets.lock.json").read_text())
    diar = json.loads((REPO / "scripts/diar/assets.lock.json").read_text())["model"]
    npu = json.loads((REPO / "scripts/npu/context.lock.json").read_text())
    folder, name = HOME / "models/nemotron-3-diarization", "Nemotron-3-Diarization.nemo"
    nemo, gguf = folder / name, folder / "gguf/nemotron3-diar-bf16.gguf"
    steps = recipe(nemo, gguf)

    # 해시 계산은 GIL 을 놓으므로 파일마다 한 스레드씩 함께 돌린다.
    with ThreadPoolExecutor() as pool:
        jobs = []
        for model, group, precision in (("asr-f16", "gguf-f16", "F16"), ("asr-q8_0", "gguf-q8", "Q8_0")):
            lock = asr[group]
            ((file_name, sha),) = lock["files"].items()
            entry = {
                "id": model,
                "repository": lock["url"].removeprefix("https://huggingface.co/"),
                "revision": lock["revision"],
                "license": lock["license"],
                "precision": precision,
            }
            jobs.append((entry, pool.submit(pinned, [HOME / lock["dest"] / file_name], file_name, [sha])))
        # 칩마다 하나씩. 아직 올리지 않은 것은 받을 수 없으므로 앱의 목록에 넣지 않는다.
        bundles = {}
        for soc, chip in npu["chips"].items():
            if chip["revision"] is None:
                print(f"{soc} 용은 아직 올리지 않아 뺀다")
                continue
            contexts = [HOME / chip["dest"] / file for file in chip["files"]]
            entry = {
                "id": "asr-npu-w8",
                "repository": chip["url"].removeprefix("https://huggingface.co/"),
                "revision": chip["revision"],
                "license": npu["license"],
                "precision": "INT8+FP16",
                "soc": soc,
                "isMeasured": chip["measured"],
                "parts": [{"name": path.name, "size": path.stat().st_size} for path in contexts],
            }
            bundles[soc] = pool.submit(pinned, contexts, chip["bundle"]["name"], list(chip["files"].values()))
            jobs.append((entry, bundles[soc]))
        source = pool.submit(pinned, [nemo], name, [diar["files"][name]])
        entry = {
            "id": "diar-bf16",
            "repository": diar["repo"],
            "revision": diar["revision"],
            "license": diar["license"],
            "precision": "BF16",
        }
        jobs.append((entry, pool.submit(pinned, [gguf], gguf.name)))
        assembled = assemble(steps, nemo)
        models = [{**entry, "file": job.result()} for entry, job in jobs]

    for soc, bundle in bundles.items():
        if bundle.result()["sha256"] != npu["chips"][soc]["bundle"]["sha256"]:
            raise SystemExit(f"이어 붙인 {soc} 용 문맥 바이너리가 올린 파일과 다르다")
    if assembled != models[-1]["file"]["sha256"]:
        raise SystemExit("조립한 결과가 convert_gguf.py 의 GGUF 와 다르다")
    models[-1]["recipe"] = {
        "name": name,
        "size": source.result()["size"],
        "sha256": source.result()["sha256"],
        "steps": "diar-bf16.recipe.json",
    }

    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "diar-bf16.recipe.json").write_text(json.dumps(steps, separators=(",", ":")) + "\n")
    (OUT / "catalog.json").write_text(json.dumps(models, indent=1, ensure_ascii=False) + "\n")
    for model in models:
        print(f"{model['id']}: {model['file']['size']:,} 바이트, {model['file']['sha256']}")
    print(f"조립법 {len(steps)}단계, 결과가 PC 의 GGUF 와 바이트까지 같다")


if __name__ == "__main__":
    main()
