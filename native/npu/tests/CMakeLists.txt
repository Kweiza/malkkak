add_executable(test_encoder test_encoder.cpp fake_npu.cpp ../src/encoder.cpp ../src/relay.cpp)
target_include_directories(test_encoder PRIVATE ../include ../src "${MG_ASR_INCLUDE}")
target_compile_options(test_encoder PRIVATE -Wall -Wextra -Werror)
add_test(NAME npu_encoder COMMAND test_encoder)
