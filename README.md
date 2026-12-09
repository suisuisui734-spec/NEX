# NEX — Native Execution System

NEX is an ARM64-first hybrid runtime foundation for Android. Its native C/C++ core is intended to orchestrate established upstream components for Windows compatibility (Wine/Proton), x86-64 execution translation (Box64), and graphics translation (DXVK/VKD3D-Proton).

## Current status

**Foundation and graphics-probe milestone in progress.** The repository contains a portable C++20 runtime lifecycle core, configuration validation, a C ABI, host unit tests, host CI, and an Android-only Vulkan physical-device probe. The probe identifies GPU vendors (including ARM Mali), Vulkan/driver versions, device-local memory heaps, and selected optional features. It is not yet a complete Android application, production Windows runtime, or installable APK. No FPS improvement is claimed until reproducible device benchmarks support it.

## Design targets

- Android `arm64-v8a`, Android NDK, C++20.
- Mali-aware graphics policy using the Vulkan driver supplied by Android/the device vendor.
- Never force Qualcomm Turnip on Mali devices.
- Upstream-first compatibility components with pinned versions, commits, and license notices.
- Measured frame-time, CPU/GPU, memory, shader-stutter, and thermal telemetry.
- Stable interfaces between the native core and future Android/JNI integration.

## Build and test

See [BUILDING.md](BUILDING.md) for host and Android ARM64 build commands. See [ARCHITECTURE.md](ARCHITECTURE.md) for subsystem boundaries and performance constraints. See [docs/GRAPHICS_POLICY.md](docs/GRAPHICS_POLICY.md) for graphics probe behavior and limitations.

The Android CI workflow builds the native core for `arm64-v8a` and publishes the static library as a workflow artifact. It does not produce an APK.
