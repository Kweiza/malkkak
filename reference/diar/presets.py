"""모델 카드(README.md, revision 52a4326...)의 스트리밍 설정표. 단위는 80 ms 프레임.

native/diar 의 `mg_diar_preset_config` 와 같은 값이어야 한다(tests 에서 맞춰 본다).
"""

PRESETS = {
    # 이름: (spkcache_len, fifo_len, chunk_len, chunk_right_context, spkcache_update_period)
    "offline": (264, 40, 340, 40, 300),
    "low_latency": (264, 264, 9, 4, 222),
    "very_low_latency": (264, 264, 6, 2, 222),
    "ultra_low_latency": (264, 264, 3, 1, 222),
}


def apply_to_nemo(model, name):
    set_streaming(model, PRESETS[name])


def set_streaming(model, geometry):
    """NeMo 모델에 설정을 넣고 NeMo 자체 검사를 돌린다."""
    cache, fifo, chunk, right, period = geometry
    m = model.sortformer_modules
    m.spkcache_len = cache
    m.fifo_len = fifo
    m.chunk_len = chunk
    m.chunk_right_context = right
    m.chunk_left_context = 0
    m.spkcache_update_period = period
    model._check_streaming_parameters()
