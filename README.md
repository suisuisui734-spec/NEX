# NEX — Native Execution System

NEX is an ARM64-first hybrid runtime foundation for Android. Its native C/C++ core is intended to orchestrate established upstream components for Windows compatibility (Wine/Proton), x86-64 execution translation (Box64), and graphics translation (DXVK/VKD3D-Proton).

## Current status

The repository contains a portable C++20 runtime core, configuration validation, a C ABI, Box64 process adapter, initial Wine/Proton compatibility planning, an Android Vulkan physical-device probe, and an Android JNI application bridge. The `android-app` module is an ARM64-only integration smoke-test app that loads `libnex_android.so`, creates/starts/stops the native runtime, and displays a Vulkan device summary. It is not yet a complete game launcher or bundled Windows runtime.

## Android bridge

- Java facade: `android-app/src/main/java/com/suisuisui/nex/NexBridge.java`.
- JNI registration: `android/jni/nex_jni.cpp`.
- Native shared library: `libnex_android.so`.
- ABI: `arm64-v8a`.
- Use `NexBridge.createRuntime()`, initialize/start/stop, and always call `destroyRuntime()` exactly once.
- `graphicsSummary()` returns a JSON snapshot of Vulkan device information.

## Build debug APK

Requires JDK 17, Android SDK, NDK 26.3.11579264, CMake 3.22.1, and Gradle 8.9.

```sh
gradle --no-daemon :android-app:assembleDebug
```

The `NEX Android APK` GitHub Actions workflow builds and uploads the debug APK. Release signing is not configured.

## Compatibility limitations

Wine/Proton and Box64 binaries are not bundled yet. Prefix creation, Steam's Proton launcher environment, game deployment, DXVK/VKD3D setup, and actual game testing remain later milestones. No FPS gain is claimed without device benchmarks.
