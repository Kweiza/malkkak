package app.malgyeol.core.engine.jni

/**
 * `native/npu/include/malgyeol_npu_encoder.h`. 실패하면 [NativeEngineException] 을 던진다.
 *
 * 처음 부를 때 ONNX Runtime 이 함께 올라온다. 올리지 못하는 기기에서는 [LinkageError] 가 난다.
 */
internal object NpuNative {
    init {
        System.loadLibrary("malgyeol_npu_jni")
    }

    /**
     * 장치와 파일이 있는지만 본다. 모델이 이 기기에 맞지 않으면 전사하는 도중에 실패한다.
     *
     * @param libraryDir 앱의 라이브러리가 풀려 있는 폴더. DSP 가 여기서 제 라이브러리를 파일로 읽는다.
     */
    external fun open(libraryDir: String, modelDir: String): Long

    /** [AsrNative.openWithEncoder] 에 넘길 것. [npu] 를 닫을 때까지만 쓴다. */
    external fun encoder(npu: Long): Long

    /** 이 encoder 를 쓰는 전사 엔진을 먼저 닫는다. */
    external fun close(npu: Long)
}
