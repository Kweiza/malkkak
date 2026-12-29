package app.malgyeol.core.engine.ipc;

import app.malgyeol.core.engine.ipc.WordChangeMessage;

parcelable PieceMessage {
    long beginSample;
    long endSample;
    String text;
    String[] words;
    /** 단어마다 시작, 끝(ms). */
    long[] times;
    boolean isFailed;
    WordChangeMessage[] changes;
}
