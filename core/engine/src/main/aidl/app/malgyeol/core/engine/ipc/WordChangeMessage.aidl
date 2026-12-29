package app.malgyeol.core.engine.ipc;

/** 자주 쓰는 단어로 바꿔 적은 자리. 자리는 PieceMessage 의 text 와 words 를 기준으로 센다. */
parcelable WordChangeMessage {
    String word;
    String original;
    int start;
    int end;
    /** 시각을 맞추지 못했으면 -1. */
    int firstWord;
    int wordCount;
    float scoreGap;
}
