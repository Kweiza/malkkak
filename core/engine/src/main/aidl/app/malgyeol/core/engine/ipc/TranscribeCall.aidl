package app.malgyeol.core.engine.ipc;

parcelable TranscribeCall {
    String modelPath;
    boolean useGpu;
    String audioPath;
    /** 언어 코드 또는 "auto". */
    String language;
    boolean isCleanStyle;
    long startSample;
}
