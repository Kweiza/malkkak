# 앱이 올리는 라이브러리 넷.
#
#   malgyeol_engine       전사 + 화자 분리 + ggml 한 벌. 엔진 프로세스에서만 올린다.
#   malgyeol_npu_jni      NPU encoder. ONNX Runtime 과 QNN 은 여기에만 걸려 있다. NPU 로 전사할 때만 엔진 프로세스에서 올린다.
#   malgyeol_attribution  화자 배정. ggml 이 없고 가벼워 앱 본체에서 올린다.
#   malgyeol_words        등록할 단어를 엔진이 받는지, 이 기기에서 엔진이 도는지. 이것도 앱 본체에서 올린다.
#
# 엔진의 목적 파일을 이 안에 바로 넣는다. 엔진마다 있는 공유 라이브러리를 따로 실으면 ggml 이 두 벌이 된다.

function(mg_jni_library name)
  add_library(${name} SHARED ${ARGN} jni_util.cpp)
  target_include_directories(${name} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
  target_compile_options(${name} PRIVATE -Wall -Wextra -Wshadow -Werror)
  set_target_properties(${name} PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON
                                           LINK_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/exports.map)
  # 밖으로는 JNI_OnLoad 하나만 보인다. 나머지는 쓰이지 않으면 지워진다. 16 KB 페이지 기기에서도 올라간다.
  target_link_options(${name} PRIVATE
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map -Wl,--gc-sections -Wl,--no-undefined
    -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
endfunction()

# 전사 엔진은 공유 라이브러리 타깃만 내놓는다. 소스와 설정을 거기서 읽어 와 베껴 적지 않는다.
get_target_property(_asr_dir malgyeol_asr SOURCE_DIR)
get_target_property(_asr_sources malgyeol_asr SOURCES)
list(TRANSFORM _asr_sources PREPEND "${_asr_dir}/")
add_library(mg_asr_objects OBJECT ${_asr_sources})
target_include_directories(mg_asr_objects PUBLIC ${_asr_dir}/include PRIVATE ${_asr_dir}/src)
target_compile_definitions(mg_asr_objects PRIVATE $<TARGET_PROPERTY:malgyeol_asr,COMPILE_DEFINITIONS>)
target_link_libraries(mg_asr_objects PUBLIC transcribe ggml)
set_target_properties(mg_asr_objects PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)

mg_jni_library(malgyeol_engine engine_jni.cpp transcriber_jni.cpp diarizer_jni.cpp)
target_link_libraries(malgyeol_engine PRIVATE mg_asr_objects mg_diar_api)
target_compile_definitions(malgyeol_engine PRIVATE $<TARGET_PROPERTY:malgyeol_asr,COMPILE_DEFINITIONS>)

mg_jni_library(malgyeol_npu_jni npu_jni.cpp)
target_link_libraries(malgyeol_npu_jni PRIVATE malgyeol_npu)

mg_jni_library(malgyeol_attribution attribution_jni.cpp)
target_link_libraries(malgyeol_attribution PRIVATE mg_align_core)

# 전사 엔진과 같은 목적 파일을 넣되 런타임(transcribe, ggml)은 잇지 않는다. 위의 둘에 쓰는 함수만 남고 나머지는
# 링커가 지운다. 그 함수들이 언젠가 런타임을 쓰게 되면 여기서 링크가 실패해 알 수 있다.
mg_jni_library(malgyeol_words words_jni.cpp)
target_sources(malgyeol_words PRIVATE $<TARGET_OBJECTS:mg_asr_objects>)
target_include_directories(malgyeol_words PRIVATE ${_asr_dir}/include)
