package app.malgyeol.core.engine.ipc;

import app.malgyeol.core.engine.ipc.DiarizeCall;
import app.malgyeol.core.engine.ipc.IEngineCallback;
import app.malgyeol.core.engine.ipc.TranscribeCall;

/** 엔진 프로세스. 한 번에 하나만 돌린다. 결과는 콜백으로만 온다. 도중에 멈추려면 프로세스를 끝낸다. */
interface IEngine {
    int processId();
    oneway void transcribe(in TranscribeCall call, IEngineCallback callback);
    oneway void diarize(in DiarizeCall call, IEngineCallback callback);
}
