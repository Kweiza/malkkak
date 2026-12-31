package app.malgyeol.core.engine.ipc;

import android.os.SharedMemory;

parcelable DiarizeCall {
    String modelPath;
    String audioPath;
    long totalSamples;
    long startSample;
    /** 녹음하는 중인 소리다. 뒤가 와야 정해지는 끝부분은 내지 않고, 녹음에 CPU 를 양보한다. */
    boolean isGrowing;
    /** 앞서 저장한 엔진 상태. 약 2MB 라 Binder 로 바로 못 보낸다. 처음이면 null. */
    @nullable SharedMemory state;
}
