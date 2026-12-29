package app.malgyeol.core.engine.ipc;

import app.malgyeol.core.engine.ipc.ActivityMessage;
import app.malgyeol.core.engine.ipc.PieceMessage;
import app.malgyeol.core.engine.ipc.StartedMessage;

/**
 * 앞의 셋은 받는 쪽이 저장을 마칠 때까지 돌아오지 않는다. 엔진은 그동안 다음 조각을 시작하지 않는다.
 * false 를 돌려주면 엔진이 멈춘다. 뒤의 셋 가운데 하나가 모델을 내린 뒤 마지막으로 한 번 온다.
 */
interface IEngineCallback {
    boolean onStarted(in StartedMessage message);
    /** 함께 저장해야 하는 구간들과, 다음에 이어 갈 자리. */
    boolean onPieces(in PieceMessage[] pieces, long nextSample);
    boolean onActivity(in ActivityMessage message);
    /** device 는 ComputeDevice 의 이름이고, 새로 돌린 것이 없으면 null 이다. */
    oneway void onFinished(@nullable String device, double acceleratorShare);
    oneway void onCancelled();
    /** failure 는 EngineFailure 의 이름이다. */
    oneway void onFailed(String failure, String detail);
}
