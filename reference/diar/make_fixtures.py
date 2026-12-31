#!/usr/bin/env python3
"""native/diar/tests/fixtures 의 정답을 공식 NeMo 코드로 만든다.

  make_fixtures.py native/diar/tests/fixtures

speaker_cache_*.bin : 공식 SortformerModules.streaming_update 를 여러 번 돌린 입력과 상태
mel.bin             : 합성 PCM 과 공식 전처리의 로그 멜
engine.bin          : AMI ES2004a(CC-BY-4.0) 80 초 지점 8 초를 작은 설정으로 돌린 확률
형식은 little-endian int32 머리 뒤에 float32 가 이어진다(tests/check.h 의 Fixture).
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import numpy as np
import torch

SPEAKERS, DIM = 8, 4


def activity(rng, frames, state):
    """말차례가 이어지고 가끔 겹치는 그럴듯한 화자 확률."""
    out = np.zeros((frames, SPEAKERS), np.float32)
    for t in range(frames):
        if rng.random() < 0.04:
            state["now"] = int(rng.integers(0, state["people"]))
            state["also"] = int(rng.integers(0, state["people"])) if rng.random() < 0.3 else None
            state["silent"] = rng.random() < 0.15
        out[t] = rng.uniform(0, 0.03, SPEAKERS)
        if not state["silent"]:
            out[t, state["now"]] = rng.uniform(0.45, 1.0)
            if state["also"] is not None:
                out[t, state["also"]] = rng.uniform(0.3, 0.95)
    return out


def speaker_cache_case(path, seed, people, geometry, steps):
    from nemo.collections.asr.modules.sortformer_modules import SortformerModules

    cache, fifo, chunk, right, period = geometry
    m = SortformerModules(
        num_spks=SPEAKERS, fc_d_model=DIM, tf_d_model=DIM, spkcache_len=cache, fifo_len=fifo,
        chunk_len=chunk, chunk_right_context=right, spkcache_update_period=period,
        chunk_left_context=0, spkcache_sil_frames_per_spk=1, use_learnable_sil_emb=True,
    ).eval()
    rng = np.random.default_rng(seed)
    silence = rng.normal(size=DIM).astype(np.float32)
    m.learnable_sil_emb.data = torch.from_numpy(silence)
    state = m.init_streaming_state(batch_size=1, device="cpu")
    talk = {"now": 0, "also": None, "silent": False, "people": people}
    with open(path, "wb") as f, torch.no_grad():
        np.array([SPEAKERS, DIM, *geometry, steps], np.int32).tofile(f)
        silence.tofile(f)
        for _ in range(steps):
            before = state.spkcache.shape[1] + state.fifo.shape[1]
            embeddings = rng.normal(size=(chunk + right, DIM)).astype(np.float32)
            probs = activity(rng, before + chunk + right, talk)
            state, _ = m.streaming_update(
                state, torch.from_numpy(embeddings)[None], torch.from_numpy(probs)[None], lc=0, rc=right
            )
            compressed = bool(state.spkcache_compressed)
            np.array([before + chunk + right, state.spkcache.shape[1], state.fifo.shape[1], compressed],
                     np.int32).tofile(f)
            embeddings.tofile(f)
            probs.tofile(f)
            state.spkcache[0].numpy().tofile(f)
            if compressed:
                state.spkcache_preds[0].numpy().tofile(f)
            state.fifo[0].numpy().tofile(f)
    print(path, os.path.getsize(path))


def engine_case(path, model):
    import soundfile as sf
    from presets import set_streaming

    seconds, geometry = 8, (32, 8, 16, 4, 16)  # 짧은 음성으로도 캐시 압축까지 간다
    wav = os.path.expanduser("~/Developments/malgyeol/datasets/ami/mhm/ES2004a.Mix-Headset.wav")
    pcm, rate = sf.read(wav, start=80 * 16000, frames=seconds * 16000, dtype="float32")
    assert rate == 16000 and len(pcm) == seconds * 16000
    set_streaming(model, geometry)
    with torch.inference_mode():
        probs = model(audio_signal=torch.from_numpy(pcm)[None], audio_signal_length=torch.tensor([len(pcm)]))
    with open(path, "wb") as f:
        np.array([seconds, *geometry], np.int32).tofile(f)
        probs[0].contiguous().numpy().tofile(f)
    print(path, tuple(probs.shape))


def mel_case(path, model):
    rng = np.random.default_rng(7)
    n = 16000 + 77  # hop 으로 나눠떨어지지 않는 길이
    t = np.arange(n) / 16000
    wave = 0.3 * np.sin(2 * np.pi * (200 + 1500 * t) * t) + 0.02 * rng.normal(size=n)
    wave[6000:9000] = 0  # 디지털 무음
    pcm = np.clip(np.round(wave * 32768), -32768, 32767).astype(np.int16).astype(np.float32) / 32768
    with torch.inference_mode():
        mel, length = model.process_signal(torch.from_numpy(pcm)[None], torch.tensor([n]))
    mel = mel[0, :, : int(length[0])].T.contiguous().numpy()
    with open(path, "wb") as f:
        np.array([n, *mel.shape], np.int32).tofile(f)
        pcm.tofile(f)
        mel.tofile(f)
    print(path, mel.shape)


def main():
    out = sys.argv[1]
    offline = (264, 40, 340, 40, 300)
    # 작은 설정: 첫 압축 전에 여러 번 쌓이는 경로와 update_period 로 정해지는 pop 을 지난다.
    small = (32, 10, 3, 1, 8)
    speaker_cache_case(os.path.join(out, "speaker_cache_offline.bin"), 1, 4, offline, 5)
    speaker_cache_case(os.path.join(out, "speaker_cache_crowded.bin"), 2, 8, offline, 3)
    speaker_cache_case(os.path.join(out, "speaker_cache_small.bin"), 3, 3, small, 40)
    from run_nemo import DEFAULT_NEMO, load_model

    model, _ = load_model(DEFAULT_NEMO, "offline")
    mel_case(os.path.join(out, "mel.bin"), model)
    engine_case(os.path.join(out, "engine.bin"), model)


if __name__ == "__main__":
    main()
