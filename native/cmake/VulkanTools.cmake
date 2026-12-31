# Android 용 Vulkan backend 를 빌드할 때 NDK 에 없는 것을 채운다: C++ 헤더(vulkan.hpp), SPIR-V 헤더,
# 셰이더 컴파일러. 헤더는 scripts/asr/fetch_assets.py 가 고정한 판을 받아 둔 third_party 의 것이다.
if(DEFINED ENV{MALGYEOL_HOME})
  set(_mg_third_party "$ENV{MALGYEOL_HOME}/third_party")
else()
  set(_mg_third_party "$ENV{HOME}/Developments/malgyeol/third_party")
endif()

find_program(MG_GLSLC glslc PATHS /opt/homebrew/bin /usr/local/bin "${ANDROID_NDK}/shader-tools/darwin-x86_64"
             NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set(Vulkan_INCLUDE_DIR "${_mg_third_party}/Vulkan-Headers/include" CACHE PATH "" FORCE)
set(Vulkan_GLSLC_EXECUTABLE "${MG_GLSLC}" CACHE FILEPATH "" FORCE)

# SPIRV-Headers 는 헤더뿐이라 설치하지 않고 패키지 설명만 만들어 준다.
set(_mg_spirv "${CMAKE_BINARY_DIR}/spirv-headers")
file(WRITE "${_mg_spirv}/SPIRV-HeadersConfig.cmake" "
if(NOT TARGET SPIRV-Headers::SPIRV-Headers)
  add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
  set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES
    INTERFACE_INCLUDE_DIRECTORIES \"${_mg_third_party}/SPIRV-Headers/include\")
endif()
")
set(SPIRV-Headers_DIR "${_mg_spirv}" CACHE PATH "" FORCE)
