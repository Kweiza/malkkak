package app.malgyeol.core.engine.ipc;

import android.os.SharedMemory;

parcelable TranscribeCall {
    String modelPath;
    boolean useGpu;
    /** NPU 에서 돌릴 encoder 가 든 폴더. NPU 를 쓰지 않으면 null. 있으면 useGpu 는 false 다. */
    @nullable String npuEncoderPath;
    /** 전사하기 전에 NPU 가 맞는 답을 내는지 본다. 결과는 onNpuChecked 로 온다. */
    boolean checksNpu;
    String audioPath;
    /** 언어 코드 또는 "auto". */
    String language;
    boolean isCleanStyle;
    /** 글이 빠진 자리를 다시 듣는다. */
    boolean rehearsMissed;
    long startSample;
    /** 녹음하는 중인 소리다. 녹음에 CPU 를 양보한다. */
    boolean isGrowing;
    /** 자주 쓰는 단어. 한 줄에 하나인 UTF-8 이다. 한도까지 채우면 1MB 를 넘어 Binder 로 바로 못 보낸다. 없으면 null. */
    @nullable SharedMemory words;
}
