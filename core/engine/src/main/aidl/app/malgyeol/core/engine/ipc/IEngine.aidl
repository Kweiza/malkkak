package app.malgyeol.core.engine.ipc;

import app.malgyeol.core.engine.ipc.DiarizeCall;
import app.malgyeol.core.engine.ipc.IEngineCallback;
import app.malgyeol.core.engine.ipc.TranscribeCall;

/** 엔진 프로세스. 한 번에 하나만 돌린다. 결과는 콜백으로만 온다. */
interface IEngine {
    int processId();
    oneway void transcribe(in TranscribeCall call, IEngineCallback callback);
    oneway void diarize(in DiarizeCall call, IEngineCallback callback);
    /** 지금 도는 것을 멈춘다. 멈춘 뒤 onCancelled 가 온다. */
    oneway void cancel();
}
