set(MG_DIAR_TEST_MODEL "$ENV{HOME}/Developments/malgyeol/models/nemotron-3-diarization/gguf/nemotron3-diar-bf16.gguf"
    CACHE FILEPATH "실제 모델이 필요한 시험에 쓰는 GGUF. 없으면 그 시험은 Skipped 로 나온다")
set(MG_DIAR_TEST_WAV "$ENV{HOME}/Developments/malgyeol/datasets/ami/mhm/ES2004a.Mix-Headset.wav"
    CACHE FILEPATH "여러 사람이 말하는 16 kHz mono WAV")

function(mg_diar_test name)
  add_executable(${name} ${name}.cpp)
  target_link_libraries(${name} PRIVATE mg_diar_api)
  target_include_directories(${name} PRIVATE ${PROJECT_SOURCE_DIR}/src)
  mg_diar_target(${name})
endfunction()

function(mg_diar_add_case target name)
  add_test(NAME ${name} COMMAND ${target} ${ARGN})
  set_tests_properties(${name} PROPERTIES SKIP_RETURN_CODE 77 TIMEOUT 300)
endfunction()

mg_diar_test(test_speaker_cache)
foreach(case offline crowded small)
  mg_diar_add_case(test_speaker_cache speaker_cache_${case}
                   ${CMAKE_CURRENT_SOURCE_DIR}/fixtures/speaker_cache_${case}.bin)
endforeach()
mg_diar_add_case(test_speaker_cache speaker_cache_rules)

mg_diar_test(test_mel)
mg_diar_add_case(test_mel mel ${MG_DIAR_TEST_MODEL} ${CMAKE_CURRENT_SOURCE_DIR}/fixtures/mel.bin)

# 한 번에 하나씩 이름으로 부른다. ctest -j 로 함께 돌리려고 나눴다.
mg_diar_test(test_engine)
mg_diar_add_case(test_engine engine_reference reference ${MG_DIAR_TEST_MODEL} ${MG_DIAR_TEST_WAV}
                 ${CMAKE_CURRENT_SOURCE_DIR}/fixtures/engine.bin)
foreach(case chunk_sizes flush save_restore cancel errors)
  mg_diar_add_case(test_engine engine_${case} ${case} ${MG_DIAR_TEST_MODEL} ${MG_DIAR_TEST_WAV})
endforeach()
