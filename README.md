# NEX — Native Execution System

## Project direction and implementation priority

NEX is primarily an Android ARM64 Windows execution system, not a launcher/UI redesign project. The launcher is only a thin control surface; the execution backend, runtime integrity and device compatibility take priority.

The target execution chain is:

Android ARM64/Bionic -> PRoot -> Debian ARM64/glibc rootfs -> Box64 ARM64 dynarec -> Wine 11 WoW64 x86_64 -> Windows application/game.

The graphics policy is Mali-first and vendor-driver-respecting: detect the actual Vulkan implementation, use the device's supported system stack, and never force Turnip on Mali. Modular profiles and optimizations must be validated by measured launch reliability, CPU overhead, frame time, memory use and thermals; no "native-like" percentage or FPS gain is claimed without repeatable device benchmarks.

### Active order of work

1. Make Runtime Pack install deterministic on Android, including symlink/hardlink fidelity and checksum validation.
2. Prove the full PRoot -> glibc -> Box64 -> Wine chain on physical Android hardware.
3. Verify prefix creation, Windows executable launch, process lifecycle and file access.
4. Establish Mali Vulkan surface/swapchain and renderer compatibility without replacing vendor drivers.
5. Add measurements and optimize Box64/Wine/graphics integration based on observed bottlenecks.
6. Keep the game library UI minimal; universal game-library polish is secondary until the execution path is proven.

Folder scanning and the Play button are experimental UI integration, not evidence of successful Windows game execution. Any feature that cannot correctly map Android storage to the guest Linux filesystem must remain disabled or clearly marked until implemented and device-tested.

NEX is an ARM64-first Android runtime orchestration project with a Mali-first graphics policy. Its Windows compatibility path is based on established components rather than claiming that Wine or Box64 makes a Windows game native.

## Current implementation

The repository contains:
- C++20 runtime lifecycle core and validated configuration.
- C ABI for lifecycle, Vulkan probing, diagnostics and process control.
- Mali-aware Android Vulkan physical-device detection.
- Host-side Box64 -> Wine process adapter and Android PRoot -> Box64 -> Wine process adapter, both using argv/execve without shell interpolation.
- Wine/Proton-Wine-binary launch planning and existing-prefix validation for the host adapter.
- Android JNI facade and ARM64 debug APK.
- .nexpak v2 builder/verifier and Android private-storage importer, preserving regular files, directories, symlinks, hardlinks and POSIX permission bits with SHA-256 verification, visible install progress and cooperative cancellation.
- Pinned-source Android/Bionic PRoot ARM64 cross-build, guarded Android-source compatibility patch, ELF/interpreter/linkage checks and a downloadable PRoot component artifact.
- GitHub Actions for host tests, Android ARM64 compilation, APK packaging, Runtime Pack contract tests and PRoot source builds.

## Android execution architecture

The intended Linux game-runtime path is:

Android ARM64/Bionic app -> PRoot (Android/Bionic) -> AArch64 Linux/glibc rootfs -> Box64 -> x86_64 Wine -> Windows game.

This distinction matters: the official Box64 compile guide labels native Termux builds experimental and says they do not run Linux binaries. It documents a separate ARM64 build configuration for CHRoot/PRoot environments. See the [Box64 compile guide](https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux) and [upstream maintainer discussion](https://github.com/ptitSeb/box64/discussions/752).

The Android app's Runtime Pack importer expects PRoot as the native executable, a separate Linux/glibc rootfs, Box64 inside that rootfs, and x86_64 Wine inside that rootfs. The Android PRoot adapter now launches that chain without a shell, binds /dev, /proc, /sys, the selected game folder and the existing Wine prefix, then maps the game EXE into the guest path. The direct Box64->Wine adapter remains host-only.

## Android app

- Java facade: android-app/src/main/java/com/suisuisui/nex/NexBridge.java
- Runtime pack installer: android-app/src/main/java/com/suisuisui/nex/RuntimePackManager.java
- JNI implementation: android/jni/nex_jni.cpp
- Native library: libnex_android.so
- Target ABI: arm64-v8a
- Debug APK workflow: NEX Android APK

The app imports a package from a user-selected document and installs it into app-private storage only after verifying the independently supplied archive SHA-256, manifest, file hashes, target metadata and entrypoint ELF machine types. The installer reports archive-copy and extraction progress, supports cancellation between I/O chunks, and removes incomplete staging data on failure. Import success does not prove that every Linux shared library, syscall, PRoot bind mount, graphics path or game is compatible.

## Runtime Pack 0.13.2 CI milestone

The current main branch assembles the existing PRoot, Debian Bookworm ARM64/glibc rootfs, Box64 and Wine 11 artifacts into a verified .nexpak without rebuilding those components. The assembly workflow passed its in-rootfs Box64/Wine version smoke test and uploaded the runtime pack artifact.

- Runtime Pack assembly: https://github.com/suisuisui734-spec/NEX/actions/runs/48440610837
- The Android installer UI now displays copy/extraction progress and offers cancellation. Its Android APK is rebuilt by the Android workflow after these changes.

The Android installer now rejects a package if its required glibc loaders, Box64 support files, Wine x86_64 libraries, WoW64 PE builtin modules, guest mount directories or writable `/tmp` are missing. The same runtime-layout validation runs again before a desktop/game session. This is a structural preflight only: the remaining gate is a real install and launch test on Android hardware. No game compatibility, Mali rendering, FPS or thermal result is claimed yet.
## Import Runtime Pack on Android

1. Open the successful [NEX Runtime Pack assembly run](https://github.com/suisuisui734-spec/NEX/actions/runs/48440610837) and download the `nex-android-arm64-wine11-wow64-runtime-pack` artifact.
2. Extract the downloaded GitHub Actions artifact ZIP on the phone. Do not select the outer artifact ZIP in NEX.
3. In NEX, choose `nex-android-arm64-wine11-wow64.nexpak` with **Pilih .nexpak**.
4. Choose the matching `nex-android-arm64-wine11-wow64.nexpak.sha256` with **Pilih .sha256**.
5. Press **Pasang Runtime Pack**. NEX checks the package digest and manifest before extracting it into private app storage.

The `.sha256` sidecar is a separate file produced alongside the `.nexpak`; the importer reads the 64-character digest from it. Both files must come from the same downloaded artifact.
## Build

Requirements: JDK 17, Android SDK, NDK 26.3.11579264, CMake 3.22.1 and Gradle 8.9.

~~~sh
gradle --no-daemon :android-app:assembleDebug
~~~

GitHub Actions uploads the ARM64 debug APK and the standalone native core artifact. Release signing is not configured.

## Linux/glibc guest rootfs bootstrap (0.11.0-dev)

NEX now has a Debian ARM64/glibc rootfs bootstrap stage pinned to Bookworm snapshot \`20261209T000000Z\`. It runs on a native ARM64 GitHub Actions runner, executes the guest shell and glibc loader, checks ELF64/AArch64 metadata and package architectures, and rejects unsupported special filesystem objects before producing a deterministic \`.tar.zst\` intermediate artifact.

Only the generic Vulkan loader is included. Mesa, Turnip and a Mali vendor driver are excluded; a loader alone does not connect glibc software to Android's Mali userspace driver. The Box64 source revision for the next stage is recorded in \`tools/box64-source.lock.json\`.

This is a Linux/glibc rootfs base, **not** a complete \`.nexpak\`: Box64 and x86_64 Wine have not yet been built or included. See \`docs/GLIBC_ROOTFS.md\` and workflow \`NEX Linux glibc RootFS ARM64\`.

## Box64 Linux/glibc ARM64 build (0.12.0-dev)

NEX now builds the pinned upstream Box64 revision as a Linux/glibc ARM64 guest component, using Debian Bookworm on a native ARM64 runner. The build enables ARM DynaRec and the PRoot/Android-kernel signal workaround, keeps Box32 disabled for this 64-bit-only stage, and validates ELF64/AArch64, the Bookworm glibc interpreter, resolved dynamic dependencies, and the maximum required GLIBC symbol version.

The downloadable artifact is a rootfs overlay with the Box64 executable, upstream Box64 configuration and upstream x86_64 guest support libraries. It is not an Android/Bionic executable, not an independently installable APK component, and not a complete `.nexpak`. Wine is still not bundled. The `NEX Box64 Linux ARM64 glibc` workflow publishes the component and its ABI diagnostics.
## Wine 11 WoW64 and runtime integration

NEX pins Wine 11.0 stable and builds the x86_64 Linux guest with `--enable-archs=i386,x86_64` on Debian Bookworm amd64. The `NEX Runtime Integration` workflow checks all build scripts before compilation, verifies the PRoot/Box64/Wine artifact checksums, composes the Bookworm ARM64/glibc rootfs, and assembles Runtime Pack v2 on an ARM64 runner. The integration job also attempts a real `box64 /opt/wine/bin/wine --version` smoke test inside the composed rootfs before publishing the `.nexpak` artifact.

Wine entrypoint: `rootfs/opt/wine/bin/wine`. A CI-verified `.nexpak` is a runtime candidate, not proof of a successful game launch. Physical Android execution, the Mali graphics bridge, DXVK/VKD3D, display/input/audio integration and performance benchmarks remain separate validation work. See `docs/WINE_RUNTIME.md`.
## Remaining implementation and validation work

- Physical Android validation of the assembled PRoot + glibc rootfs + Box64 + Wine Runtime Pack. CI verifies assembly and runs the Wine version smoke test, but this is not a substitute for a device test.
- Linux rootfs owner/group IDs, device nodes, FIFOs and sockets; special filesystem objects are rejected instead of silently flattened.
- Signed runtime catalog and runtime download/update manager.
- Wine prefix repair/reset UI and full Proton/Steam environment. Android prefix initialization now verifies registry files, Windows system32, the C: symlink target and serializes the shared runtime session, but still needs physical-device testing.
- DXVK/VKD3D activation, graphics surface/swapchain path and Mali-specific game validation.
- Real Windows game execution tests on an Android device; the PRoot bridge is compiled and unit-tested but has not been exercised against a production runtime on hardware.
- FPS/frametime/thermal comparisons. No performance gain is claimed before measurement.

## PRoot Android component milestone (0.10.0)

NEX now builds the Android/Bionic PRoot executable from the pinned Termux Android source port, together with statically linked libandroid-shmem and talloc dependencies. The build recipe verifies the upstream source archive SHA-256 values, statically links the Bionic `rep_memset_explicit` compatibility helper required by talloc, checks the output is ELF64/AArch64 with the Android linker, and rejects dynamic dependencies on build-only libraries. The PRoot adapter passes the Termux Android `--ashmem-memfd` option.

The CI artifact is the PRoot host component only. It is not a complete NEX Runtime Pack and does not contain a Linux/glibc rootfs, Box64 or Wine. It has not yet been installed and run on a physical Android device.

Build recipe and source pins: `tools/build_proot_android.sh`, `tools/proot-android-source.lock.json`; workflow: `NEX PRoot Android ARM64`.

## Runtime Pack and launch milestone (0.9.0)

Format v2 separates the Android/Bionic PRoot executable from an AArch64 Linux/glibc rootfs containing Box64 and x86_64 Wine. The builder and installer preserve regular-file contents, directory structure, POSIX permission bits, symlink targets and hardlink relationships. Link targets are represented as manifest metadata and ordinary ZIP payloads; the installer recreates them only inside its private staging directory. The builder rejects device nodes, FIFOs, sockets and other unsupported special files rather than dropping them.

The PRoot bridge now prepares an argv-safe process launch with isolated guest paths for the game directory and Wine prefix. It is a process orchestration layer, not a native game port. The APK and CI tests do not prove that a specific PRoot binary, rootfs, Box64/Wine combination or game works on a Mali device. Rootfs owner/group IDs and special device metadata are not preserved. No production .nexpak or runtime binary payload is published yet.

Pack specification and builder: docs/RUNTIME_PACK_FORMAT.md, tools/runtime_pack.py, tools/runtime-pack-descriptor.example.json. Runtime pack contract tests run in the NEX Runtime Pack Validation workflow.
