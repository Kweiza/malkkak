package app.malgyeol.core.engine.ipc;

import android.os.SharedMemory;

parcelable TranscribeCall {
    String modelPath;
    boolean useGpu;
    String audioPath;
    /** 언어 코드 또는 "auto". */
    String language;
    boolean isCleanStyle;
    long startSample;
    /** 자주 쓰는 단어. 한 줄에 하나인 UTF-8 이다. 한도까지 채우면 1MB 를 넘어 Binder 로 바로 못 보낸다. 없으면 null. */
    @nullable SharedMemory words;
}
