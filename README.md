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


## Runtime Pack milestone (0.7.0)

The Android app now has a .nexpak import flow and a private-storage installer. It requires an archive SHA-256 obtained separately from a trusted release, checks Android arm64-v8a/Bionic pack metadata, validates the Box64 AArch64 and Wine x86-64 ELF entrypoints, verifies every declared file hash, rejects path traversal/duplicate/undeclared ZIP entries, and extracts to a staging directory before publishing the installed version.

The first pack contract deliberately includes only:
- **Box64:** native AArch64 Android/Bionic host executable and its declared host files.
- **Wine:** x86-64 Linux GNU guest runtime launched through Box64.

The app stores the verified entrypoint paths and fills the launch fields after import. A matching ELF header and checksums do not prove that all dynamic libraries, syscalls, Android linker behavior, SELinux policy or the target device are compatible.

Pack specification and builder: [docs/RUNTIME_PACK_FORMAT.md](docs/RUNTIME_PACK_FORMAT.md), [tools/runtime_pack.py](tools/runtime_pack.py). Runtime pack contract tests run in the NEX Runtime Pack Validation workflow.

No distributable runtime pack is published by this milestone. NEX still needs a reproducible upstream-pinned Box64 Android/Bionic build, a matching x86-64 Wine guest runtime with all libraries, and device-level launch verification. The app does not download these components or create Wine prefixes. DXVK/VKD3D integration and Mali game testing remain future work.
