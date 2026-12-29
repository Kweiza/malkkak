/* 시험용 최소 확인 매크로. C 와 C++ 에서 함께 쓴다. */
#ifndef MG_ASR_TEST_CHECK_H
#define MG_ASR_TEST_CHECK_H

#include <stdio.h>
#include <stdlib.h>

#define CHECK(condition)                                                          \
    do {                                                                          \
        if (!(condition)) {                                                       \
            fprintf(stderr, "%s:%d: 실패: %s\n", __FILE__, __LINE__, #condition); \
            exit(1);                                                              \
        }                                                                         \
    } while (0)

#endif
