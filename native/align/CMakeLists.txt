cmake_minimum_required(VERSION 3.22)
project(malgyeol_align LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

option(MG_ALIGN_TESTS "자동 시험" ON)
option(MG_ALIGN_SANITIZE "주소 · 정의되지 않은 동작 검사기를 켠다(PC 시험용)" OFF)
if(ANDROID)
  # 16 KB 페이지 기기에서도 올라가게 한다.
  add_link_options(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
endif()
if(MG_ALIGN_SANITIZE)
  add_compile_options(-fsanitize=address,undefined -fno-sanitize-recover=all)
  add_link_options(-fsanitize=address,undefined)
endif()

function(mg_align_target name)
  target_compile_options(${name} PRIVATE -Wall -Wextra -Wshadow -Wconversion)
  set_target_properties(${name} PROPERTIES C_VISIBILITY_PRESET hidden CXX_VISIBILITY_PRESET hidden
                                           VISIBILITY_INLINES_HIDDEN ON)
endfunction()

# 규칙은 모두 입력만 보는 순수 함수다. aligner 는 확률 조각을 단어 창에 나눠 주기만 한다.
add_library(mg_align_core OBJECT
  src/lexicon.cpp src/evidence.cpp src/attribution.cpp src/utterances.cpp src/aligner.cpp src/c_api.cpp)
target_include_directories(mg_align_core PUBLIC include src)
mg_align_target(mg_align_core)

add_library(malgyeol_align SHARED)
target_link_libraries(malgyeol_align PRIVATE mg_align_core)
if(ANDROID)
  target_link_options(malgyeol_align PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)
endif()

if(MG_ALIGN_TESTS)
  enable_testing()
  add_subdirectory(tests)
endif()
