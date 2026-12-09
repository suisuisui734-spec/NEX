# NEX — Native Execution System

NEX is an ARM64-first hybrid runtime foundation for Android. Its native C/C++ core is intended to orchestrate established upstream components for Windows compatibility (Wine/Proton), x86-64 execution translation (Box64), and graphics translation (DXVK/VKD3D-Proton).

## Current status

**Native core, graphics probe, Box64 process adapter, and initial Wine/Proton compatibility planning are implemented.** The repository contains a portable C++20 runtime lifecycle core, configuration validation, a C ABI, host unit tests, host CI, an Android-only Vulkan physical-device probe, a POSIX process adapter, and a compatibility adapter that validates an existing prefix and prepares child-process environment settings. It is not yet a complete Android application, bundled Windows runtime, or installable APK. No FPS improvement is claimed until reproducible device benchmarks support it.

## Design targets

- Android arm64-v8a, Android NDK, C++20.
- Mali-aware graphics policy using the Vulkan driver supplied by Android/the device vendor.
- Never force Qualcomm Turnip on Mali devices.
- Upstream-first compatibility components with pinned versions, commits, and license notices.
- Measured frame-time, CPU/GPU, memory, shader-stutter, and thermal telemetry.
- Stable interfaces between the native core and future Android/JNI integration.

## Compatibility adapter

The adapter selects an explicit Wine ELF or a Wine ELF supplied by a Proton distribution, validates an existing prefix, sets WINEPREFIX, and applies validated environment overrides only to the child process. It does not create prefixes or download runtimes. Proton mode currently launches the provided Proton-distribution Wine ELF directly; it does not execute Proton's launcher script or implement Steam's complete Proton environment.

## Box64 process adapter

The adapter validates paths and launches Box64 -> Wine -> Windows executable without shell command construction. Box64 and Wine binaries must be supplied by the runtime packager; this repository does not yet bundle them or configure Wine prefixes.

## Build and test

See BUILDING.md for host and Android ARM64 build commands. See ARCHITECTURE.md for subsystem boundaries and performance constraints. See docs/GRAPHICS_POLICY.md for graphics probe behavior and limitations.

The Android CI workflow builds the native core for arm64-v8a and publishes the static library as a workflow artifact. It does not produce an APK.
