# Building NEX

## Requirements
- CMake 3.22 or newer
- C++20 compiler (Clang or GCC)
- Ninja (recommended)
- Android NDK r26 or newer for ARM64 cross-compilation

## Host build and tests
```sh
cmake -S . -B build -G Ninja -DNEX_BUILD_TESTS=ON
cmake --build build
ctest --test-dir build --output-on-failure
```

## Android ARM64 core library
```sh
cmake -S . -B build-android -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DNEX_BUILD_TESTS=OFF
cmake --build build-android
```

This initial milestone produces a portable native core library, not a complete APK. Wine, Proton, Box64, DXVK, and VKD3D-Proton are not bundled yet.
