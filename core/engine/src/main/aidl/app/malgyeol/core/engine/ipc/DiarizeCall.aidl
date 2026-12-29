package app.malgyeol.core.engine.ipc;

import android.os.SharedMemory;

parcelable DiarizeCall {
    String modelPath;
    String audioPath;
    long totalSamples;
    long startSample;
    /** 앞서 저장한 엔진 상태. 약 2MB 라 Binder 로 바로 못 보낸다. 처음이면 null. */
    @nullable SharedMemory state;
}
