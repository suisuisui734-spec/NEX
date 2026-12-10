#pragma once
#ifndef __cplusplus
#include <stdbool.h>
#endif
#include <stddef.h>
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

typedef enum NexCompatibilityRuntimeKind {
    NEX_RUNTIME_WINE = 0,
    NEX_RUNTIME_PROTON_WINE_BINARY = 1
} NexCompatibilityRuntimeKind;

typedef enum NexPrefixArchitecture {
    NEX_PREFIX_WIN32 = 0,
    NEX_PREFIX_WIN64 = 1
} NexPrefixArchitecture;

typedef struct NexCompatibilityLaunchConfig {
    unsigned int runtime_kind;
    unsigned int prefix_architecture;
    const char* box64_path;
    const char* wine_binary_path;
    const char* prefix_path;
    const char* windows_executable;
    const char* working_directory;
    const char* const* game_arguments;
    size_t game_argument_count;
    const char* const* environment_names;
    const char* const* environment_values;
    size_t environment_count;
    bool disable_wine_debug;
} NexCompatibilityLaunchConfig;

typedef struct NexProcessResult {
    int exit_code;
    int termination_signal;
    int system_error;
} NexProcessResult;

typedef struct NexProotDriveMapping {
    const char* host_path;
    char drive_letter;
} NexProotDriveMapping;

typedef struct NexProotLaunchConfig {
    const char* proot_path;
    const char* rootfs_path;
    const char* box64_guest_path;
    const char* wine_guest_path;
    const char* prefix_path;
    const char* windows_executable;
    const char* working_directory;
    const char* x_server_directory_path; /* optional directory containing X0 */
    unsigned int prefix_architecture;
    const char* const* game_arguments;
    size_t game_argument_count;
    const char* const* environment_names;
    const char* const* environment_values;
    size_t environment_count;
    const char* log_file_path; /* optional host-side append-only PRoot/Box64/Wine log */
    const NexProotDriveMapping* drive_mappings; /* optional D:..Z: folder mounts */
    size_t drive_mapping_count;
} NexProotLaunchConfig;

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

/* Launches Box64 -> supplied Wine ELF -> supplied Windows executable.
 * Paths must be absolute and accessible to the app. Prefix must already exist.
 * Returns an opaque process handle or NULL. Error outputs may be NULL.
 */
void* nex_compatibility_launch(
    const NexCompatibilityLaunchConfig* config,
    unsigned int* out_compatibility_error,
    unsigned int* out_launch_error,
    int* out_system_error);

/* Launch Android/Bionic PRoot -> Linux/glibc rootfs -> Box64 -> Wine. */
void* nex_proot_launch(
    const NexProotLaunchConfig* config,
    unsigned int* out_launch_error,
    int* out_system_error);

/* Poll/wait: 1 = completed, 0 = still running/timed out, -1 = error. */
int nex_process_poll(void* process_handle, NexProcessResult* out_result);
int nex_process_wait(
    void* process_handle,
    uint64_t timeout_ms,
    NexProcessResult* out_result);
int nex_process_terminate(void* process_handle);
void nex_process_destroy(void* process_handle);

#ifdef __cplusplus
}
#endif
