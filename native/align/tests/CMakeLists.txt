function(mg_align_test name source)
  add_executable(${name} ${source})
  target_link_libraries(${name} PRIVATE mg_align_core)
  mg_align_target(${name})
endfunction()

mg_align_test(test_situations test_situations.cpp)
foreach(case backchannel backchannel_over_speech backchannel_inside_sentence change_inside_sentence change_near_word_edge interruption
             overlap_without_evidence same_speaker_after_silence zero_length_word
             word_stretched_over_silence long_spoken_word coarse_frames largest_switch_cost no_speech_between_same_speaker no_evidence_at_all
             frames_end_early chunk_sizes no_words)
  add_test(NAME ${case} COMMAND test_situations ${case})
endforeach()

mg_align_test(test_streaming test_streaming.cpp)
add_test(NAME memory_stays_bounded COMMAND test_streaming)

mg_align_test(test_out_of_memory test_out_of_memory.cpp)
add_test(NAME out_of_memory COMMAND test_out_of_memory)

# 앱이 쓰는 공유 라이브러리에 C 로 붙는다. 내보내지 않은 기호가 있으면 여기서 걸린다.
add_executable(test_c_abi test_c_abi.c)
target_include_directories(test_c_abi PRIVATE ${PROJECT_SOURCE_DIR}/include)
target_link_libraries(test_c_abi PRIVATE malgyeol_align)
mg_align_target(test_c_abi)
add_test(NAME c_abi COMMAND test_c_abi)
