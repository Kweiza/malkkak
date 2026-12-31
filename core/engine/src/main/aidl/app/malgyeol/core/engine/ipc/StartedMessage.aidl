package app.malgyeol.core.engine.ipc;

parcelable StartedMessage {
    String precision;
    String runtime;
    String settings;
    String deviceName;
    /** 여는 사이에 NPU 를 확인하느라 쓴 시간. 확인하지 않았으면 0. */
    long npuCheckMillis;
}
