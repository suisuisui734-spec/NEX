# NEX Architecture

NEX is an ARM64-first native orchestration and optimization layer for Android. Windows x86/x64 games still require Windows API compatibility (Wine/Proton) and instruction translation (Box64) where host and guest architectures differ.

## Subsystems
- Core: lifecycle, validated configuration, diagnostics, stable APIs.
- Execution adapter: validates Box64/Wine/game paths and launches Box64 with Wine and the Windows executable as separate argv elements; no shell interpolation.
- Compatibility adapter: validates an existing Wine prefix, selects an explicit Wine runtime binary (including a Wine ELF supplied by a Proton distribution), composes child-only environment variables, and creates a Box64 launch plan.
- CPU policy: observable and reversible scheduling policies; no unsafe frequency forcing.
- Graphics: Vulkan capability detection, Mali-first validation, generic Vulkan fallback.
- Memory/resource tracking: NEX-owned allocations and resource lifetimes.
- Performance telemetry: frame time, CPU/GPU, memory, shader stutter, thermal behavior.
- Android bridge: JNI, lifecycle, storage, and input integration.

## Compatibility adapter contract
The compatibility adapter accepts an existing prefix directory and never runs wineboot, downloads runtime files, or modifies a prefix. It sets WINEPREFIX for the child process and defaults WINEDEBUG to -all; additional environment overrides are validated and are applied only in the child. Prefix architecture is declared by the caller as metadata and is not inferred by inspecting prefix files.

Wine mode expects an executable Wine ELF. ProtonWineBinary mode also expects the actual Wine ELF inside a supplied Proton distribution. It does not invoke the Proton launcher script or reproduce Steam's complete Proton setup, so this is not yet full Steam/Proton integration. A caller must provide any additional Proton environment required by its distribution. No Proton package is bundled.

## Box64 launch contract
The adapter invokes box64 wine windows-game.exe [game arguments...] using fork/execv, validates absolute paths and executable permissions, sets the game working directory, and tracks the child PID. Arguments are passed individually, never through a shell. It does not bundle Box64 or Wine, create a Wine prefix, install dependencies, or guarantee game compatibility. The caller must provide compatible runtime binaries and storage permissions.

## Graphics policy
Query Vulkan properties and features at runtime. Never force Turnip on Mali or bundle unverified drivers. Prefer the device Vulkan driver and provide explicit capability checks.

## Performance policy
Measure reproducible baselines before tuning. Adaptive changes must be bounded, observable, reversible, and tested. Never disable Android thermal protections or claim FPS gains without comparative benchmarks.
