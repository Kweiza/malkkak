package app.malgyeol.core.engine.ipc;

/** 조각 하나를 실제로 계산한 자리. */
parcelable PlacementMessage {
    /** ComputeDevice 의 이름. 돌린 연산이 없으면 null. */
    @nullable String device;
    double acceleratorShare;
}
