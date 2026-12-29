#!/usr/bin/env python3
"""NPU 가 낸 encoder 출력을 공식 decoder 와 단어 시각 헤드에 넣어 전사한다. encoder 말고는 공식 추론 그대로다.

  uv run --project reference/npu reference/npu/transcribe_npu.py <출력 폴더> --list <WAV 목록> --out out.jsonl

<출력 폴더>/<파일 이름>.<조각 번호>/{encoded,block8,block24}.f16 를 읽는다(make_inputs.py 가 정한 이름).
한 줄의 모양은 reference/asr/transcribe_official.py 와 같아서 bench/asr/score.py 가 견준다.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
import soundfile
import torch
from transformers.models.cohere_asr_v2.modeling_cohere_asr_v2 import CohereAsrV2EncoderModelOutput

from official import SAMPLE_RATE, best_device, load_model, load_processor


class RecordedEncoder(torch.nn.Module):
    """공식 encoder 자리에 앉아, 셈하는 대신 기기에서 가져온 출력을 돌려준다."""

    def __init__(self, encoder, folder: Path):
        super().__init__()
        self.folder, self.config, self.names = folder, encoder.config, []
        self.lengths = encoder._get_output_attention_mask  # 공식 규칙으로 쓰는 걸음을 센다

    def read(self, name: str, tensor: str, steps: int) -> torch.Tensor:
        data = np.fromfile(self.folder / name / f"{tensor}.f16", np.float16).reshape(-1, self.config.hidden_size)
        return torch.from_numpy(data[:steps].astype(np.float32))

    def forward(self, input_features, attention_mask=None, output_hidden_states=None, **_):
        mask = self.lengths(attention_mask)
        used = mask.sum(-1).tolist()

        def gather(tensor: str) -> torch.Tensor:
            rows = [self.read(name, tensor, steps) for name, steps in zip(self.names, used, strict=True)]
            return torch.nn.utils.rnn.pad_sequence(rows, batch_first=True).to(input_features.device)

        # 헤드가 읽는 자리(블록 i 의 출력은 hidden_states[i + 1])만 채운다
        states = {index: gather(f"block{index - 1}") for index in output_hidden_states or ()}
        hidden = tuple(states.get(index) for index in range(self.config.num_hidden_layers + 1))
        return CohereAsrV2EncoderModelOutput(last_hidden_state=gather("encoded"), hidden_states=hidden, attention_mask=mask.int())


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("recorded", type=Path)
    parser.add_argument("--list", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--engine", default="npu", help="결과에 적을 이름")
    args = parser.parse_args()

    processor, model = load_processor(), load_model(best_device())
    recorded = RecordedEncoder(model.model.encoder, args.recorded)
    model.model.encoder = recorded
    with args.out.open("w") as out:
        for line in args.list.read_text().splitlines():
            wav = Path(line)
            audio, rate = soundfile.read(wav, dtype="float32", always_2d=True)
            if rate != SAMPLE_RATE:
                raise SystemExit(f"16 kHz 가 아니다: {wav}")
            inputs = processor.apply_transcription_request([audio.mean(axis=1)], language="ko").to(model.device)
            index = inputs["audio_chunk_index"]
            recorded.names = [f"{wav.stem}.{chunk}" for chunk in range(len(index))]
            outputs = model.generate(**inputs, return_alignment_logits=True)
            row = processor.align_word_timestamps(
                processor.decode(outputs.sequences, skip_special_tokens=True), outputs.alignment_logits,
                inputs["attention_mask"], language="ko", audio_chunk_index=index,
            )[0]  # fmt: skip
            words = [[w["text"], *(round(time * 1000) for time in w["timestamp"])] for w in row.get("chunks", [])]
            record = {
                "file": line, "status": "ok", "duration_ms": round(len(audio) * 1000 / rate), "text": row["text"],
                "words": words, "unaligned_words": len(row.get("unaligned_words", [])), "piece_count": len(index),
                "engine": {"engine": args.engine},
            }  # fmt: skip
            out.write(json.dumps(record, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
