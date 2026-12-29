# 전사 엔진(native/asr)이 쓰는 transcribe.cpp 의 ggml 을 그대로 쓴다.
#
# 앱에서 두 엔진을 한 CMake 프로젝트로 묶으면 이미 있는 ggml 타깃을 쓰므로 ggml 은 한 벌만 들어간다.
# 따로 빌드할 때는 고정한 commit 에서 ggml/ 만 빌드 폴더에 푼다. 공용 체크아웃은 고치지 않는다.
if(TARGET ggml)
  return()
endif()

if(DEFINED ENV{MALGYEOL_HOME})
  set(_mg_home "$ENV{MALGYEOL_HOME}")
else()
  set(_mg_home "$ENV{HOME}/Developments/malgyeol")
endif()
set(MG_TRANSCRIBE_CPP_DIR "${_mg_home}/third_party/transcribe.cpp" CACHE PATH "transcribe.cpp git 체크아웃")

function(_mg_pinned_commit lock out)
  file(READ "${lock}" json)
  string(JSON commit GET "${json}" transcribe-cpp commit)
  set(${out} "${commit}" PARENT_SCOPE)
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${lock}")
endfunction()

set(_mg_scripts "${CMAKE_CURRENT_LIST_DIR}/../../../scripts")
_mg_pinned_commit("${_mg_scripts}/diar/assets.lock.json" MG_GGML_COMMIT)
if(EXISTS "${_mg_scripts}/asr/assets.lock.json")
  _mg_pinned_commit("${_mg_scripts}/asr/assets.lock.json" _mg_asr_commit)
  if(NOT _mg_asr_commit STREQUAL MG_GGML_COMMIT)
    message(FATAL_ERROR "전사와 화자 분리의 transcribe.cpp commit 이 다르다: ${_mg_asr_commit} / ${MG_GGML_COMMIT}")
  endif()
endif()

set(_mg_source "${CMAKE_BINARY_DIR}/ggml-src")
set(_mg_stamp "${CMAKE_BINARY_DIR}/ggml-src.stamp")
set(_mg_current "")
if(EXISTS "${_mg_stamp}")
  file(READ "${_mg_stamp}" _mg_current)
endif()
if(NOT _mg_current STREQUAL MG_GGML_COMMIT)
  if(NOT EXISTS "${MG_TRANSCRIBE_CPP_DIR}/.git")
    message(FATAL_ERROR "transcribe.cpp 가 없다. 먼저: scripts/diar/fetch_assets.sh sources")
  endif()
  message(STATUS "transcribe.cpp ${MG_GGML_COMMIT} 의 ggml 을 푼다")
  file(REMOVE_RECURSE "${_mg_source}")
  file(MAKE_DIRECTORY "${_mg_source}")
  execute_process(
    COMMAND git -C "${MG_TRANSCRIBE_CPP_DIR}" archive --format=tar -o "${CMAKE_BINARY_DIR}/ggml-src.tar"
            "${MG_GGML_COMMIT}" ggml
    COMMAND_ERROR_IS_FATAL ANY)
  file(ARCHIVE_EXTRACT INPUT "${CMAKE_BINARY_DIR}/ggml-src.tar" DESTINATION "${_mg_source}")
  file(REMOVE "${CMAKE_BINARY_DIR}/ggml-src.tar")
  file(WRITE "${_mg_stamp}" "${MG_GGML_COMMIT}")
endif()

# PC 도 폰과 같은 ggml CPU 커널을 쓴다. Accelerate, Metal, OpenMP 를 켜면 PC 에서 잰 정확도가
# 폰에서 도는 코드의 것이 아니게 된다.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(off GGML_NATIVE GGML_METAL GGML_BLAS GGML_ACCELERATE GGML_OPENMP GGML_BUILD_TESTS
            GGML_BUILD_EXAMPLES)
  set(${off} OFF CACHE BOOL "" FORCE)
endforeach()
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "arm64|aarch64" AND NOT GGML_CPU_ARM_ARCH)
  # 전사 엔진과 같은 값. i8mm 을 켜면 ggml 이 tinyBLAS 를 빼서 느려진다(transcribe.cpp #194).
  set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()
add_subdirectory("${_mg_source}/ggml" "${CMAKE_BINARY_DIR}/ggml" EXCLUDE_FROM_ALL)
