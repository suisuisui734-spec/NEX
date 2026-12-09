# Building NEX

## Requirements
- CMake 3.22 or newer
- C++20 compiler (Clang or GCC)
- Ninja (recommended)
- Android NDK r26 or newer for ARM64 cross-compilation

## Host build and tests
~~~sh
cmake -S . -B build -G Ninja -DNEX_BUILD_TESTS=ON
cmake --build build
ctest --test-dir build --output-on-failure
~~~

## Android ARM64 core library
~~~sh
cmake -S . -B build-android -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DNEX_BUILD_TESTS=OFF
cmake --build build-android
~~~

This builds the NEX native library and Android APK integration. The Android game-launch bridge is intentionally disabled until PRoot process execution and Linux rootfs path binding are implemented.

## Building a Runtime Pack

The package format models an Android/Bionic host with a separate Linux/glibc rootfs:

- PRoot is a native Android ARM64/Bionic executable in components/proot.
- The complete AArch64 Linux/glibc rootfs is staged in rootfs.
- Box64 is built as an AArch64 Linux/glibc executable inside rootfs, not as a native Termux executable.
- Wine is a compatible x86_64 Linux guest distribution inside the same rootfs.

The official Box64 compile guide warns that its native Termux build is experimental and will not run Linux binaries; it documents the ARM64 build mode for CHRoot/PRoot separately:
https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux

The descriptor at tools/runtime-pack-descriptor.example.json uses the whole rootfs directory for the rootfs component. The Box64 and Wine component records are metadata-only entrypoint references. The pack builder scans regular files, preserves executable mode, hashes each file and validates the three ELF entrypoints.

~~~sh
python tools/runtime_pack.py build \
  --descriptor tools/runtime-pack-descriptor.example.json \
  --root ./runtime-staging \
  --output ./nex-runtime-arm64.nexpak
~~~

Verify a published archive against its out-of-band digest:

~~~sh
python tools/runtime_pack.py verify \
  --package ./nex-runtime-arm64.nexpak \
  --expected-sha256 <trusted-release-sha256>
~~~

The Android app asks for the same trusted digest before import. Do not distribute a package built from placeholder revisions or unverified binaries.

Current format v2 supports regular files, directories, symbolic links, hardlinks and POSIX permission bits. Rootfs symlink targets are checked so they cannot climb outside the guest filesystem; the Python builder and Android installer apply the same rule. The manifest is compact UTF-8 JSON with an 8 MiB limit. Owner/group IDs, device nodes, FIFOs, sockets, capabilities and extended attributes are not represented; unsupported special filesystem objects are rejected.

The Android PRoot launch bridge and Runtime Pack importer are implemented, but a complete package is only considered ready after the `NEX Runtime Integration` workflow has built all pinned components, verified their digests, run the ARM64 Box64-to-Wine smoke test, assembled the `.nexpak` and passed package verification. Even then, physical-device game execution, graphics, audio/input and performance still require separate testing.
