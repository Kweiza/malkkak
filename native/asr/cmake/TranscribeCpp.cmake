# 고정한 commit 의 transcribe.cpp 를 빌드 폴더에 풀고 patches/ 를 얹는다.
#
# 공용 체크아웃(third_party/transcribe.cpp)은 다른 일감도 쓰므로 고치지 않는다.
# commit 은 scripts/asr/assets.lock.json 에서 읽는다.

if(DEFINED ENV{MALGYEOL_HOME})
    set(_mg_home "$ENV{MALGYEOL_HOME}")
else()
    set(_mg_home "$ENV{HOME}/Developments/malgyeol")
endif()
set(MG_TRANSCRIBE_CPP_DIR "${_mg_home}/third_party/transcribe.cpp" CACHE PATH "transcribe.cpp git 체크아웃")

set(_mg_lock "${CMAKE_CURRENT_LIST_DIR}/../../../scripts/asr/assets.lock.json")
file(READ "${_mg_lock}" _mg_lock_json)
string(JSON MG_TRANSCRIBE_COMMIT GET "${_mg_lock_json}" transcribe-cpp commit)
file(GLOB _mg_patches CONFIGURE_DEPENDS "${CMAKE_CURRENT_LIST_DIR}/../patches/*.patch")
list(SORT _mg_patches)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${_mg_lock}" ${_mg_patches})

set(_mg_key "${MG_TRANSCRIBE_COMMIT}")
foreach(patch IN LISTS _mg_patches)
    file(SHA256 "${patch}" _hash)
    string(APPEND _mg_key " ${_hash}")
endforeach()

set(MG_TRANSCRIBE_SOURCE "${CMAKE_BINARY_DIR}/transcribe.cpp-src")
set(_mg_stamp "${CMAKE_BINARY_DIR}/transcribe.cpp-src.stamp")
set(_mg_current "")
if(EXISTS "${_mg_stamp}")
    file(READ "${_mg_stamp}" _mg_current)
endif()

if(NOT _mg_current STREQUAL _mg_key)
    if(NOT EXISTS "${MG_TRANSCRIBE_CPP_DIR}/.git")
        message(FATAL_ERROR "transcribe.cpp 가 없다. 먼저: python3 scripts/asr/fetch_assets.py transcribe-cpp")
    endif()
    message(STATUS "transcribe.cpp ${MG_TRANSCRIBE_COMMIT} 를 풀고 패치를 얹는다")
    file(REMOVE_RECURSE "${MG_TRANSCRIBE_SOURCE}")
    file(MAKE_DIRECTORY "${MG_TRANSCRIBE_SOURCE}")
    execute_process(
        COMMAND git -C "${MG_TRANSCRIBE_CPP_DIR}" archive --format=tar -o "${CMAKE_BINARY_DIR}/transcribe.cpp.tar"
                "${MG_TRANSCRIBE_COMMIT}"
        COMMAND_ERROR_IS_FATAL ANY)
    file(ARCHIVE_EXTRACT INPUT "${CMAKE_BINARY_DIR}/transcribe.cpp.tar" DESTINATION "${MG_TRANSCRIBE_SOURCE}")
    file(REMOVE "${CMAKE_BINARY_DIR}/transcribe.cpp.tar")
    foreach(patch IN LISTS _mg_patches)
        execute_process(
            COMMAND patch -p1 --forward --batch -i "${patch}"
            WORKING_DIRECTORY "${MG_TRANSCRIBE_SOURCE}"
            OUTPUT_QUIET
            COMMAND_ERROR_IS_FATAL ANY)
    endforeach()
    file(WRITE "${_mg_stamp}" "${_mg_key}")
endif()

set(TRANSCRIBE_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_INSTALL OFF CACHE BOOL "" FORCE)
add_subdirectory("${MG_TRANSCRIBE_SOURCE}" "${CMAKE_BINARY_DIR}/transcribe.cpp" EXCLUDE_FROM_ALL)
# transcribe 는 자기 헤더를 CMAKE_SOURCE_DIR 에서 찾아 최상위 프로젝트일 때만 맞는다.
target_include_directories(transcribe BEFORE PUBLIC "${MG_TRANSCRIBE_SOURCE}/include")
