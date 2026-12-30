cmake_minimum_required(VERSION 3.22)
project(malgyeol_npu CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# 전사 엔진과 만나는 자리는 그 헤더 하나다(encoder 를 받는 모양). 서로의 라이브러리는 링크하지 않는다.
set(MG_ASR_INCLUDE "${CMAKE_CURRENT_SOURCE_DIR}/../asr/include")

if(NOT ANDROID)
    # NPU 는 기기에만 있다. PC 에서는 mg_npu_* 를 흉내로 바꿔 그 위의 것만 시험한다.
    enable_testing()
    add_subdirectory(tests)
    return()
endif()

# QNN 과 ONNX Runtime 은 저장소에 넣지 않는다. scripts/npu/build_onnxruntime.sh 가 원격 측정을 빼고 만든 자리를 가리킨다.
set(MG_NPU_ORT "" CACHE PATH "build_onnxruntime.sh 가 설치한 폴더(include, lib)")
option(MG_NPU_TOOLS "재는 도구(mg-npu)와 시험 앱의 JNI 도 빌드한다" ON)

add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION "${MG_NPU_ORT}/lib/libonnxruntime.so"
    INTERFACE_INCLUDE_DIRECTORIES "${MG_NPU_ORT}/include/onnxruntime")

add_library(malgyeol_npu SHARED src/npu.cpp src/relay.cpp src/encoder.cpp src/check.cpp)
target_include_directories(malgyeol_npu PUBLIC include "${MG_ASR_INCLUDE}")
target_link_libraries(malgyeol_npu PRIVATE onnxruntime)
target_compile_options(malgyeol_npu PRIVATE -Wall -Wextra)
# mg_npu_* 만 내보낸다
target_link_options(malgyeol_npu PRIVATE -Wl,-z,max-page-size=16384 "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/src/exports.map")
set_target_properties(malgyeol_npu PROPERTIES LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/src/exports.map")

if(NOT MG_NPU_TOOLS)
    return()
endif()

add_library(npu_chain STATIC cli/chain.cpp src/relay.cpp)
target_link_libraries(npu_chain PUBLIC malgyeol_npu)
target_compile_options(npu_chain PRIVATE -Wall -Wextra)

add_executable(mg-npu cli/main.cpp)
target_link_libraries(mg-npu PRIVATE npu_chain)
target_link_options(mg-npu PRIVATE -Wl,-z,max-page-size=16384)

# 시험 앱(probe-app)의 JNI
add_library(npuprobe SHARED probe-app/probe_jni.cpp)
target_link_libraries(npuprobe PRIVATE npu_chain)
target_link_options(npuprobe PRIVATE -Wl,-z,max-page-size=16384)
