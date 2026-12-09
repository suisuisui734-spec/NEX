#pragma once
#ifndef __cplusplus
#include <stdbool.h>
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct NexRuntimeConfig {
    unsigned int profile; /* 0 stability, 1 balanced, 2 performance */
    unsigned int log_level; /* 0..5 */
    bool enable_telemetry;
    bool prefer_mali_backend;
} NexRuntimeConfig;

void* nex_runtime_create(void);
void nex_runtime_destroy(void* handle);
int nex_runtime_initialize(void* handle, const NexRuntimeConfig* config);
int nex_runtime_start(void* handle);
int nex_runtime_stop(void* handle);
unsigned int nex_runtime_state(void* handle);

#ifdef __cplusplus
}
#endif
