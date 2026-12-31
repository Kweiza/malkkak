"""기기 실측 결과를 읽는 도구(scripts/asr/samples.py, heat.py)."""

import json
import subprocess
import sys
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[3] / "scripts/asr"
sys.path.insert(0, str(SCRIPTS))
from samples import read_samples  # noqa: E402

OLD = "100.0\t4000\t5\t4300\t1500\t8000\t90\t60000\t2"  # 표면 온도 칸이 없던 때


def record(status, started, finished):
    pieces = [
        {"begin_sample": i * 160000, "end_sample": (i + 1) * 160000, "finished_s": at} for i, at in enumerate(finished)
    ]
    return json.dumps({"file": "/a.wav", "status": status, "started_s": started, "pieces": pieces})


def test_old_results_have_no_skin_temperature(tmp_path):
    path = tmp_path / "samples.tsv"
    path.write_text(f"{OLD}\n{OLD}\t41.5\n")
    old, new = read_samples(path)
    assert (old.gpu_celsius, old.thermal_status, old.skin_celsius) == (60.0, 2, None)
    assert new.skin_celsius == 41.5


def test_heat_counts_the_pieces_before_the_stop(tmp_path):
    (tmp_path / "samples.tsv").write_text("".join(f"{t}\t1\t0\t0\t1\t1\t50\t{t}000\t1\t{t - 60}\n" for t in range(100, 160)))
    (tmp_path / "stopped.jsonl").write_text(record("cancelled", 100, [105, 115]) + "\n")
    (tmp_path / "out.jsonl").write_text(record("ok", 140, [150]) + "\n")

    def rows(*options):
        command = [sys.executable, str(SCRIPTS / "heat.py"), str(tmp_path), *options]
        out = subprocess.run(command, check=True, capture_output=True, text=True).stdout
        return [[cell.strip() for cell in line.split("|")[1:-1]] for line in out.splitlines()[2:]]

    # 지난 시간, 조각, 음성, 걸린 시간, 배속 ... 표면 온도
    each = rows()
    assert [row[:5] for row in each] == [
        ["5초", "1", "10.0초", "5.0초", "2.00배"],
        ["15초", "1", "10.0초", "10.0초", "1.00배"],
        ["50초", "1", "10.0초", "10.0초", "1.00배"],
    ]
    assert each[0][7] == "42.5도"  # 100~105초의 평균
    assert [row[:4] for row in rows("--every", "30")] == [["15초", "2", "20.0초", "15.0초"], ["50초", "1", "10.0초", "10.0초"]]
