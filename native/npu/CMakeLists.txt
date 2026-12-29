cmake_minimum_required(VERSION 3.22)
project(malgyeol_npu CXX)

# QNN 라이브러리는 저장소에 넣지 않는다. scripts/npu/fetch_assets.py 가 받아 푼 자리를 가리킨다.
set(MG_NPU_ORT "" CACHE PATH "onnxruntime-android AAR 를 푼 폴더")

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)

add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION "${MG_NPU_ORT}/jni/${ANDROID_ABI}/libonnxruntime.so"
    INTERFACE_INCLUDE_DIRECTORIES "${MG_NPU_ORT}/headers")

add_library(malgyeol_npu SHARED src/npu.cpp)
target_include_directories(malgyeol_npu PUBLIC include)
target_link_libraries(malgyeol_npu PRIVATE onnxruntime)
target_compile_options(malgyeol_npu PRIVATE -Wall -Wextra)
target_link_options(malgyeol_npu PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL)

add_library(npu_chain STATIC cli/chain.cpp)
set_target_properties(npu_chain PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(npu_chain PUBLIC malgyeol_npu)
target_compile_options(npu_chain PRIVATE -Wall -Wextra)

add_executable(mg-npu cli/main.cpp)
target_link_libraries(mg-npu PRIVATE npu_chain)
target_link_options(mg-npu PRIVATE -Wl,-z,max-page-size=16384)

# 시험 앱(probe-app)의 JNI
add_library(npuprobe SHARED probe-app/probe_jni.cpp)
target_link_libraries(npuprobe PRIVATE npu_chain)
target_link_options(npuprobe PRIVATE -Wl,-z,max-page-size=16384)
