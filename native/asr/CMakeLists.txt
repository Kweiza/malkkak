cmake_minimum_required(VERSION 3.22)
project(malgyeol_asr LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

option(MG_ASR_VULKAN "Vulkan backend 를 넣는다" OFF)
option(MG_ASR_TOOLS "GGUF 양자화 도구(transcribe-quantize)도 빌드한다" OFF)
option(MG_ASR_ALLOW_UNSAFE_PRECISION "Vulkan 에서 양자화 모델도 받는다. 기기가 맞는 답을 내는지 재 볼 때만 켠다" OFF)
if(ANDROID)
    set(_mg_host OFF)
else()
    set(_mg_host ON)
endif()
option(MG_ASR_CLI "mg-asr 명령줄 도구를 빌드한다" ON)
option(MG_ASR_TESTS "시험을 빌드한다" ${_mg_host})

if(ANDROID)
    # 아무것도 안 주면 dotprod 없는 기본 arm64 로 나와 Q8 이 크게 느리다. i8mm 은
    # 일부러 뺀다: 켜면 ggml 이 tinyBLAS 를 빼 버려 M2 이후에서 1.2~2.1배 느렸다
    # (transcribe.cpp #194). src/malgyeol_asr.cpp 의 cpu_supported 와 짝이다.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "")
    # Adreno 드라이버가 8비트 벡터 셰이더를 틀리게 컴파일한다(patches/0002).
    set(GGML_VULKAN_AVOID_8BIT_VECTORS ON CACHE BOOL "")
endif()
set(TRANSCRIBE_VULKAN ${MG_ASR_VULKAN} CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TOOLS ${MG_ASR_TOOLS} CACHE BOOL "" FORCE)
include(cmake/TranscribeCpp.cmake)

# native/jni 가 이 타깃의 SOURCES 를 이 폴더에서의 상대 경로로 읽는다. 시험도 뒤의 목록을 쓴다.
set(MG_ASR_WORD_SOURCES src/word_list.cpp src/sound.cpp src/particles.cpp)
add_library(malgyeol_asr SHARED src/malgyeol_asr.cpp src/pcm_source.cpp ${MG_ASR_WORD_SOURCES})
target_include_directories(malgyeol_asr PUBLIC include PRIVATE src)
target_link_libraries(malgyeol_asr PRIVATE transcribe ggml)
target_compile_options(malgyeol_asr PRIVATE -Wall -Wextra -Werror)
# 풀어 놓은 소스에는 .git 이 없어 런타임이 제 commit 을 모른다.
string(SUBSTRING "${MG_TRANSCRIBE_COMMIT}" 0 12 _mg_short_commit)
target_compile_definitions(malgyeol_asr PRIVATE MG_RUNTIME_COMMIT="${_mg_short_commit}+mg"
    $<$<BOOL:${MG_ASR_ALLOW_UNSAFE_PRECISION}>:MG_ASR_ALLOW_UNSAFE_PRECISION>)
set_target_properties(malgyeol_asr PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)

# mg_asr_* 만 내보낸다. 화자 분리 엔진이 다른 ggml 을 들고 있어도 한 프로세스에서
# 기호가 부딪히지 않는다.
if(APPLE)
    target_link_options(malgyeol_asr PRIVATE "-Wl,-exported_symbol,_mg_asr_*")
else()
    target_link_options(malgyeol_asr PRIVATE
        "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/src/exports.map" "-Wl,--gc-sections")
    set_target_properties(malgyeol_asr PROPERTIES LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/src/exports.map")
endif()
if(ANDROID)
    # 16 KB 페이지 기기에서도 올라가게 한다.
    target_link_options(malgyeol_asr PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
endif()

if(MG_ASR_CLI)
    add_executable(mg-asr cli/mg_asr_cli.cpp)
    # NPU encoder 는 헤더의 모양만 쓰고 라이브러리는 --npu 를 줄 때 dlopen 한다.
    target_include_directories(mg-asr PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../npu/include")
    target_link_libraries(mg-asr PRIVATE malgyeol_asr ${CMAKE_DL_LIBS})
    target_compile_options(mg-asr PRIVATE -Wall -Wextra -Werror)
    if(ANDROID)
        target_link_options(mg-asr PRIVATE "-Wl,-z,max-page-size=16384")
    endif()
endif()

if(MG_ASR_TESTS)
    enable_testing()
    add_subdirectory(tests)
endif()
