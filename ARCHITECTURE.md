# NEX Architecture

NEX is an ARM64-first native orchestration and optimization layer for Android. Windows x86/x64 games still require Windows API compatibility (Wine/Proton) and instruction translation (Box64) where host and guest architectures differ.

## Android integration
The Android app loads the `nex_android` shared library using `System.loadLibrary`. JNI methods are explicitly registered in `JNI_OnLoad`. JNI is a thin boundary: lifecycle and configuration operations delegate to the existing C API, while the Vulkan summary serializes probe results to JSON. Runtime handles are opaque pointers represented as Java longs and must be destroyed exactly once by the caller.

## Subsystems
- Core: lifecycle, validated configuration, diagnostics, stable APIs.
- Execution adapter: validates Box64/Wine/game paths and launches Box64 with the Windows executable as separate argv elements.
- Compatibility adapter: validates existing prefixes, selects explicit Wine ELF, and composes child-only environment variables.
- Graphics: Vulkan capability detection, Mali-first validation, generic Vulkan fallback.
- Android bridge: JNI registration, application lifecycle, and Java facade.
- Performance telemetry: future frame-time, CPU/GPU, memory, shader-stutter, and thermal measurements.

## Build and packaging
Gradle's Android application plugin invokes the root CMake project. CMake builds `nex_core` as a PIC static library and links it into `nex_android` as a JNI shared library. The sample app currently targets `arm64-v8a` only. See README.md for build requirements.

## Compatibility limitations
The compatibility adapter accepts an existing prefix and explicit Wine ELF. Proton mode currently expects the actual Wine ELF supplied by a Proton distribution; it does not run the Proton launcher or reconstruct Steam's setup. No Box64/Wine/Proton binaries are bundled. The sample APK is an integration smoke test, not a full Windows game launcher.

## Mali policy
Query Vulkan features at runtime. Never force Turnip on Mali or bundle unverified drivers. Prefer the device's system Vulkan implementation and provide explicit capability checks.
