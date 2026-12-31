package app.malgyeol.core.engine.ipc;

import android.os.SharedMemory;
import app.malgyeol.core.engine.ipc.PlacementMessage;

parcelable ActivityMessage {
    long firstFrame;
    int frameMicros;
    int speakerCount;
    float[] probabilities;
    PlacementMessage placement;
    /** 이 조각 다음부터 이어 갈 자리와 그때의 엔진 상태. 콜백이 돌아가면 엔진이 이 메모리를 다시 쓴다. */
    long nextSample;
    SharedMemory state;
    int stateBytes;
}
