package app.malgyeol.core.engine.ipc;

import app.malgyeol.core.engine.ipc.WordChangeMessage;

parcelable PieceMessage {
    long beginSample;
    long endSample;
    String text;
    String[] words;
    /** 단어마다 시작, 끝(ms). */
    long[] times;
    /** 단어마다, 빠진 말을 다시 들어 되찾은 것인가. */
    boolean[] recovered;
    boolean isFailed;
    WordChangeMessage[] changes;
}
