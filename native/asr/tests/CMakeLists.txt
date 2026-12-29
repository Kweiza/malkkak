add_executable(test_pcm_source test_pcm_source.cpp ../src/pcm_source.cpp)
target_include_directories(test_pcm_source PRIVATE ../src)
add_test(NAME pcm_source COMMAND test_pcm_source)

add_executable(test_c_abi test_c_abi.c)
target_link_libraries(test_c_abi PRIVATE malgyeol_asr)
add_test(NAME c_abi COMMAND test_c_abi)

# 실제 모델로 도는 시험. MG_ASR_TEST_MODEL 이 없으면 건너뜀으로 표시된다.
add_executable(test_model test_model.cpp ../src/pcm_source.cpp)
target_include_directories(test_model PRIVATE ../src)
target_link_libraries(test_model PRIVATE malgyeol_asr)
add_test(NAME model COMMAND test_model)
set_tests_properties(model PROPERTIES SKIP_RETURN_CODE 77 TIMEOUT 600)

foreach(name IN ITEMS test_pcm_source test_c_abi test_model)
    target_compile_options(${name} PRIVATE -Wall -Wextra -Werror)
endforeach()
