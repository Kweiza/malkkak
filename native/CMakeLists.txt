# 전사, 화자 분리, 화자 배정 엔진을 한 프로젝트로 묶는다.
#
# 전사를 먼저 넣는다. 화자 분리의 cmake/Ggml.cmake 는 ggml 타깃이 이미 있으면 그것을 쓰므로
# 두 엔진이 전사 쪽의 ggml(고정한 commit 에 패치를 얹은 것) 한 벌을 함께 쓴다.
cmake_minimum_required(VERSION 3.22)
project(malgyeol LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

# 화자 배정은 ggml 을 쓰지 않아 묶어도 달라질 것이 없고, 시험 이름(test_c_abi)이 전사와 겹친다.
# 그 시험은 scripts/align/test.sh 로 따로 돌린다.
set(MG_ALIGN_TESTS OFF CACHE BOOL "" FORCE)

if(ANDROID)
  # 앱에는 native/jni 의 라이브러리만 들어간다. 도구와 시험은 엔진마다 있는 스크립트로 만든다.
  set(MG_ASR_CLI OFF CACHE BOOL "" FORCE)
  set(MG_ASR_TESTS OFF CACHE BOOL "" FORCE)
  set(MG_DIAR_TOOLS OFF CACHE BOOL "" FORCE)
  set(MG_NPU_TOOLS OFF CACHE BOOL "" FORCE)
endif()
if(MG_ASR_VULKAN)
  include(cmake/VulkanTools.cmake)
endif()

enable_testing()
add_subdirectory(asr)
add_subdirectory(diar)
add_subdirectory(align)
if(ANDROID)
  # NPU encoder(malgyeol_npu)는 따로 빌드한 ONNX Runtime 이 있어야 한다. 그 자리를 -DMG_NPU_ORT 로 받는다.
  # 앱 빌드는 build-logic 의 malgyeol.npu.libraries 가 파일을 확인하고 준다.
  add_subdirectory(npu)
  add_subdirectory(jni)
endif()
