package app.malgyeol.core.common

/** 모델을 받거나 파일을 가져온 뒤에도 녹음할 자리로 남기는 양. 48kHz 로 한 시간 반쯤 된다. */
const val ROOM_FOR_RECORDING_BYTES = 512L * 1024 * 1024
