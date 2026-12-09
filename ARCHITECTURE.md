# NEX Architecture

NEX is an ARM64-first native orchestration and optimization layer for Android. Windows x86/x64 games still require Windows API compatibility (Wine/Proton) and instruction translation (Box64) where host and guest architectures differ.

## Android integration
The Android app loads `nex_android` using `System.loadLibrary`. JNI methods are registered explicitly in `JNI_OnLoad`. Runtime lifecycle, graphics-probe, launch and process-control calls cross a C ABI. Java owns opaque runtime/process handles and must release each handle exactly once.

## Compatibility execution path
The launch path is:
1. Validate absolute Box64, Wine ELF, prefix, game executable and working-directory paths.
2. Validate executable permissions and that the prefix directory already exists.
3. Compose WINEPREFIX, optional WINEDEBUG=-all, and caller environment overrides.
4. Start Box64 with Wine ELF, game EXE and individual game arguments via execve, without shell interpolation.
5. Return an opaque process handle for polling, waiting, termination and cleanup.

The prefix is not created or mutated. Prefix architecture is supplied as metadata. The Proton mode accepts a Wine ELF from a Proton distribution; it does not invoke the Proton launcher or reproduce Steam's environment.

## Android path and binary constraints
Paths entered by the sample app must already be absolute and accessible to the app process. The code does not convert Storage Access Framework content URIs into executable paths or copy large game directories. Binary formats, Android linker dependencies, SELinux and execution permissions can prevent arbitrary Linux executables from running on Android. Box64 and Wine must be built/configured for the target Android runtime environment; desktop Linux binaries must not be assumed compatible.

## Subsystems
- Core: lifecycle, validated configuration, diagnostics and stable APIs.
- Execution adapter: Box64 process invocation, child environment and process lifecycle.
- Compatibility adapter: Wine/Proton Wine ELF selection and existing-prefix validation.
- Graphics: Vulkan capability detection, Mali-first validation, generic Vulkan fallback.
- Android bridge: JNI registration, Java facade, launch controls and Vulkan summary.
- Performance telemetry: frame-time, CPU/GPU, memory, shader-stutter and thermal metrics (future).

## Mali policy
Query Vulkan features at runtime. Never force Turnip on Mali or bundle unverified drivers. Prefer the device's system Vulkan implementation and require explicit capability checks.

## Validation policy
Host unit tests verify state handling, input validation and process-control contracts. Android CI verifies ARM64 compilation and APK packaging. Actual game compatibility and performance require on-device testing with a verified runtime pack; CI success alone does not establish these.
