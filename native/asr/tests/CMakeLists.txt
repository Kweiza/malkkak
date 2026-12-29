list(TRANSFORM MG_ASR_WORD_SOURCES PREPEND ../)

add_executable(test_pcm_source test_pcm_source.cpp ../src/pcm_source.cpp)
target_include_directories(test_pcm_source PRIVATE ../src)
add_test(NAME pcm_source COMMAND test_pcm_source)

add_executable(test_word_list test_word_list.cpp ${MG_ASR_WORD_SOURCES})
target_include_directories(test_word_list PRIVATE ../src)
add_test(NAME word_list COMMAND test_word_list)

set(MG_COHERE_SOURCE "${MG_TRANSCRIBE_SOURCE}/src/arch/cohere_v2")
add_executable(test_missed test_missed.cpp "${MG_COHERE_SOURCE}/missed.cpp" "${MG_COHERE_SOURCE}/piece.cpp")
target_include_directories(test_missed PRIVATE "${MG_COHERE_SOURCE}")
add_test(NAME missed COMMAND test_missed)

add_executable(test_c_abi test_c_abi.c)
target_link_libraries(test_c_abi PRIVATE malgyeol_asr)
add_test(NAME c_abi COMMAND test_c_abi)

# 실제 모델로 도는 시험. MG_ASR_TEST_MODEL 이 없으면 건너뜀으로 표시된다.
add_executable(test_model test_model.cpp ../src/pcm_source.cpp)
target_include_directories(test_model PRIVATE ../src)
target_link_libraries(test_model PRIVATE malgyeol_asr)
add_test(NAME model COMMAND test_model)

# 출력 한도를 작게 잡은 엔진을 따로 빌드해 한도에 걸린 조각이 가는 길을 확인한다.
# 28 은 프롬프트 6개를 빼면 22개다. 4초 남짓한 토막에 풀리는 것과 안 풀리는 것이 섞인다.
add_executable(test_redo test_redo.cpp ../src/malgyeol_asr.cpp ../src/pcm_source.cpp ${MG_ASR_WORD_SOURCES})
target_include_directories(test_redo PRIVATE ../include ../src)
target_link_libraries(test_redo PRIVATE transcribe ggml)
target_compile_definitions(test_redo PRIVATE MG_ASR_SEQUENCE_CAP=28 MG_RUNTIME_COMMIT="test")
add_test(NAME redo COMMAND test_redo)

# encoder 를 밖에서 받는 길. 밖의 encoder 는 transcribe.cpp 의 안쪽 헤더로 만든 CPU encoder 가 대신한다.
# 35초 조각은 한도에 걸리고 그 반은 거의 풀리게 잡아 다시 푸는 길도 지나간다.
add_executable(test_host_encoder test_host_encoder.cpp cpu_encoder.cpp ../src/malgyeol_asr.cpp ../src/pcm_source.cpp
    ${MG_ASR_WORD_SOURCES})
target_include_directories(test_host_encoder PRIVATE ../include ../src
    "${MG_TRANSCRIBE_SOURCE}/src" "${MG_COHERE_SOURCE}")
target_link_libraries(test_host_encoder PRIVATE transcribe ggml)
target_compile_definitions(test_host_encoder PRIVATE MG_ASR_SEQUENCE_CAP=72 MG_RUNTIME_COMMIT="test")
add_test(NAME host_encoder COMMAND test_host_encoder)

# 빠진 말 다시 듣기. 한 번은 있는 그대로, 한 번은 한도를 줄여 다시 푼 토막 안에서.
foreach(name IN ITEMS rehear rehear_redone)
    add_executable(test_${name} test_rehear.cpp cpu_encoder.cpp ../src/malgyeol_asr.cpp ../src/pcm_source.cpp
        ${MG_ASR_WORD_SOURCES})
    target_include_directories(test_${name} PRIVATE ../include ../src
        "${MG_TRANSCRIBE_SOURCE}/src" "${MG_COHERE_SOURCE}")
    target_link_libraries(test_${name} PRIVATE transcribe ggml)
    target_compile_definitions(test_${name} PRIVATE MG_RUNTIME_COMMIT="test")
    add_test(NAME ${name} COMMAND test_${name})
endforeach()
target_compile_definitions(test_rehear_redone PRIVATE MG_ASR_SEQUENCE_CAP=56)
set_tests_properties(model redo host_encoder rehear rehear_redone PROPERTIES SKIP_RETURN_CODE 77 TIMEOUT 600)

foreach(name IN ITEMS test_pcm_source test_word_list test_missed test_c_abi test_model test_redo test_host_encoder
        test_rehear test_rehear_redone)
    target_compile_options(${name} PRIVATE -Wall -Wextra -Werror)
endforeach()
