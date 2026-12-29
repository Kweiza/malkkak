cmake_minimum_required(VERSION 3.22)
project(malgyeol_diar LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

option(MG_DIAR_TOOLS "명령줄 도구와 시험" ON)
if(ANDROID)
  # 16 KB 페이지 기기에서도 올라가게 한다.
  add_link_options(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
endif()

include(cmake/Ggml.cmake)

set(MG_DIAR_WARNINGS -Wall -Wextra -Wshadow -Wconversion -Wno-sign-conversion
    -Wno-implicit-int-float-conversion)

function(mg_diar_target name)
  target_compile_options(${name} PRIVATE ${MG_DIAR_WARNINGS})
  set_target_properties(${name} PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
endfunction()

add_library(mg_diar_core STATIC
  src/mel_frontend.cpp src/speaker_cache.cpp src/encoder.cpp src/state_io.cpp src/session.cpp)
target_include_directories(mg_diar_core PUBLIC include PRIVATE src)
target_link_libraries(mg_diar_core PUBLIC ggml)
mg_diar_target(mg_diar_core)

# C ABI. 공유 라이브러리, 명령줄 도구, 시험이 같은 목적 파일을 쓴다.
add_library(mg_diar_api OBJECT src/c_api.cpp)
target_include_directories(mg_diar_api PRIVATE src)
target_link_libraries(mg_diar_api PUBLIC mg_diar_core)
mg_diar_target(mg_diar_api)

# 앱에 들어가는 공유 라이브러리. 밖으로는 C ABI 만 보인다(다른 ggml 사본과 섞이지 않는다).
add_library(malgyeol_diar SHARED)
target_link_libraries(malgyeol_diar PRIVATE mg_diar_api)
if(ANDROID)
  target_link_options(malgyeol_diar PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)
endif()

if(MG_DIAR_TOOLS)
  add_executable(mg-diar tools/diar_cli.cpp)
  target_link_libraries(mg-diar PRIVATE mg_diar_api)
  mg_diar_target(mg-diar)
  enable_testing()
  add_subdirectory(tests)
endif()
