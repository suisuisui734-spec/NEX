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


## Building a Runtime Pack
The app does not ship arbitrary runtime binaries. Prepare a staging directory containing a Box64 build for Android ARM64/Bionic and a complete x86-64 Wine guest distribution with the libraries it requires. Then update the descriptor template with exact immutable source revisions and the actual Wine build identifier.

The descriptor can point each component at a directory in the staging root. The pack builder recursively includes regular files, computes their size and SHA-256, creates the ZIP archive, reopens it and verifies the ABI of both entrypoints.

~~~sh
python tools/runtime_pack.py build \
  --descriptor tools/runtime-pack-descriptor.example.json \
  --root ./runtime-staging \
  --output ./nex-runtime-arm64.nexpak
~~~

Publish the generated archive SHA-256 separately in trusted release metadata. The Android app requires that exact digest during import. Never distribute a production pack with placeholder versions or unverified binaries.
