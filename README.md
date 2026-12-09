# NEX — Native Execution System

NEX is an ARM64-first hybrid runtime foundation for Android. Its native C/C++ core orchestrates established upstream components for Windows compatibility (Wine/Proton), x86-64 execution translation (Box64), and graphics translation (DXVK/VKD3D-Proton).

## Current implementation

The repository contains:
- C++20 runtime lifecycle core and validated configuration.
- C ABI for runtime lifecycle, Vulkan probe, compatibility launch and process control.
- Mali-aware Android Vulkan physical-device detection.
- Box64 -> Wine ELF -> Windows executable process adapter using argv/execve (no shell).
- Wine/Proton-Wine-binary compatibility planning and existing-prefix validation.
- Android JNI facade and an ARM64 debug APK launcher interface with start/check/stop controls.
- Host unit tests and Android ARM64/APK GitHub Actions workflows.

The Android UI accepts explicit absolute paths and launches only when supplied runtime/game files pass path and permission checks. It does **not** bundle or download Box64/Wine/Proton, create a Wine prefix, import game folders, or bootstrap Steam's Proton launcher. The current Proton option means an explicitly supplied Wine ELF from a Proton distribution, not full Steam/Proton setup.

## Android app

- Java facade: `android-app/src/main/java/com/suisuisui/nex/NexBridge.java`.
- JNI implementation: `android/jni/nex_jni.cpp`.
- Native library: `libnex_android.so`.
- Target ABI: `arm64-v8a`.
- Debug APK workflow: `NEX Android APK`.

The app's paths must be absolute and accessible to the app process. Android execution policy, binary ABI/linker dependencies, and file permissions must also permit execution. A desktop Linux Box64/Wine binary is not automatically an Android-compatible runtime. A device test with a specifically Android-compatible runtime pack is still required.

## Build

Requirements: JDK 17, Android SDK, NDK 26.3.11579264, CMake 3.22.1 and Gradle 8.9.

```sh
gradle --no-daemon :android-app:assembleDebug
```

GitHub Actions uploads the ARM64 debug APK and the standalone native core artifact. Release signing is not configured.

## Not yet implemented

- Runtime pack download/import and checksum verification.
- Wine prefix creation/repair.
- Full Proton launcher environment and Steam integration.
- Verified Android-compatible Box64/Wine binary pack.
- DXVK/VKD3D setup and graphics surface/swapchain testing.
- Real Windows game execution tests on Mali hardware.
- FPS/frametime comparisons. No performance gain is claimed before measurement.
