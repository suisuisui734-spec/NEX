#pragma once
#ifndef __cplusplus
#include <stdbool.h>
#endif
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct NexRuntimeConfig {
    unsigned int profile; /* 0 stability, 1 balanced, 2 performance */
    unsigned int log_level; /* 0..5 */
    bool enable_telemetry;
    bool prefer_mali_backend;
} NexRuntimeConfig;

typedef enum NexGraphicsProbeStatus {
    NEX_GRAPHICS_SUCCESS = 0,
    NEX_GRAPHICS_UNAVAILABLE = 1,
    NEX_GRAPHICS_UNSUPPORTED_PLATFORM = 2,
    NEX_GRAPHICS_ERROR = 3
} NexGraphicsProbeStatus;

typedef struct NexGraphicsDeviceInfo {
    char name[256];
    uint32_t vendor;
    uint32_t vendor_id;
    uint32_t device_id;
    uint32_t api_version;
    uint32_t driver_version;
    uint64_t device_local_memory_bytes;
    bool integrated;
    bool supports_timeline_semaphore;
    bool supports_descriptor_indexing;
} NexGraphicsDeviceInfo;

void* nex_runtime_create(void);
void nex_runtime_destroy(void* handle);
int nex_runtime_initialize(void* handle, const NexRuntimeConfig* config);
int nex_runtime_start(void* handle);
int nex_runtime_stop(void* handle);
unsigned int nex_runtime_state(void* handle);

/* Probe is performed once at creation; query the returned immutable snapshot. */
void* nex_graphics_probe_create(void);
void nex_graphics_probe_destroy(void* handle);
unsigned int nex_graphics_probe_status(void* handle);
unsigned int nex_graphics_device_count(void* handle);
int nex_graphics_device_get(
    void* handle,
    unsigned int index,
    NexGraphicsDeviceInfo* out_device);

#ifdef __cplusplus
}
#endif
