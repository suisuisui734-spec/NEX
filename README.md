# NEX — Native Execution System

NEX is an ARM64-first Android runtime orchestration project with a Mali-first graphics policy. Its Windows compatibility path is based on established components rather than claiming that Wine or Box64 makes a Windows game native.

## Current implementation

The repository contains:
- C++20 runtime lifecycle core and validated configuration.
- C ABI for lifecycle, Vulkan probing, diagnostics and process control.
- Mali-aware Android Vulkan physical-device detection.
- Host-side Box64 -> Wine ELF -> Windows executable process adapter, using argv/execve without shell interpolation.
- Wine/Proton-Wine-binary launch planning and existing-prefix validation for the host adapter.
- Android JNI facade and ARM64 debug APK.
- .nexpak builder/verifier, Android private-storage importer, archive SHA-256 checks, per-file hashes and ELF machine validation.
- GitHub Actions for host tests, Android ARM64 compilation, APK packaging and Runtime Pack contract tests.

## Android execution architecture

The intended Linux game-runtime path is:

Android ARM64/Bionic app -> PRoot (Android/Bionic) -> AArch64 Linux/glibc rootfs -> Box64 -> x86_64 Wine -> Windows game.

This distinction matters: the official Box64 compile guide labels native Termux builds experimental and says they do not run Linux binaries. It documents a separate ARM64 build configuration for CHRoot/PRoot environments. See the [Box64 compile guide](https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux) and [upstream maintainer discussion](https://github.com/ptitSeb/box64/discussions/752).

The Android app's Runtime Pack importer expects PRoot as the native executable, a separate Linux/glibc rootfs, Box64 inside that rootfs, and x86_64 Wine inside that rootfs. The old direct Box64->Wine process adapter is host-only; Android calls are rejected and the app's game-launch controls remain disabled until the PRoot process bridge is implemented.

## Android app

- Java facade: android-app/src/main/java/com/suisuisui/nex/NexBridge.java
- Runtime pack installer: android-app/src/main/java/com/suisuisui/nex/RuntimePackManager.java
- JNI implementation: android/jni/nex_jni.cpp
- Native library: libnex_android.so
- Target ABI: arm64-v8a
- Debug APK workflow: NEX Android APK

The app imports a package from a user-selected document and installs it into app-private storage only after verifying the independently supplied archive SHA-256, manifest, file hashes, target metadata and entrypoint ELF machine types. Import success does not prove that every Linux shared library, syscall, PRoot bind mount, graphics path or game is compatible.

## Build

Requirements: JDK 17, Android SDK, NDK 26.3.11579264, CMake 3.22.1 and Gradle 8.9.

~~~sh
gradle --no-daemon :android-app:assembleDebug
~~~

GitHub Actions uploads the ARM64 debug APK and the standalone native core artifact. Release signing is not configured.

## Not yet implemented

- PRoot-based Android process execution and bind-mount orchestration.
- Safe preservation and restoration of Linux rootfs symlinks and special metadata.
- A complete, reproducible PRoot + glibc rootfs + Box64 + Wine runtime pack.
- Signed runtime catalog and runtime download/update manager.
- Wine prefix creation/repair and full Proton/Steam environment.
- DXVK/VKD3D activation, graphics surface/swapchain path and Mali-specific game validation.
- Real Windows game execution tests on an Android device.
- FPS/frametime/thermal comparisons. No performance gain is claimed before measurement.

## Runtime Pack milestone (0.8.0)

Format v1 now rejects the misleading Bionic-Box64-plus-Linux-Wine layout. It requires four roles: Android/Bionic PRoot, a Linux/glibc rootfs, a Box64 AArch64/glibc entrypoint in that rootfs, and an x86_64 Linux Wine entrypoint in the same rootfs. The app verifies and installs these files but intentionally does not launch a game yet.

The current builder/importer accepts regular files only. Because a normal Linux rootfs uses symbolic links, this stage is a packaging contract and installer foundation—not a complete distributable runtime. No production .nexpak or runtime binary payload is published yet.

Pack specification and builder: docs/RUNTIME_PACK_FORMAT.md, tools/runtime_pack.py, tools/runtime-pack-descriptor.example.json. Runtime pack contract tests run in the NEX Runtime Pack Validation workflow.
