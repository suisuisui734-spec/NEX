# NEX Architecture

NEX is an ARM64-first native orchestration and optimization layer for Android. Windows x86/x64 games still require Windows API compatibility (Wine/Proton) and instruction translation (Box64) where host and guest architectures differ.

## Android integration

The Android app loads nex_android using System.loadLibrary. JNI methods are registered explicitly in JNI_OnLoad. Runtime lifecycle, graphics-probe and status calls cross a C ABI. Java owns opaque runtime/process handles and must release each handle exactly once.

## Correct Android execution architecture

The intended runtime chain is:

1. Android app process: ARM64 Android/Bionic.
2. PRoot: a native Android/Bionic ARM64 executable.
3. Linux userspace: an AArch64 glibc rootfs.
4. Box64: an AArch64 Linux/glibc host executable running inside that rootfs.
5. Wine: an x86_64 Linux guest runtime running through Box64.
6. Windows executable: loaded by Wine.

A direct execve from the Android/Bionic process into a normal Linux/glibc Box64 binary is not a supported substitute for PRoot. The official Box64 compilation guide marks native Termux as experimental and says that build does not run Linux binaries. The Android app launches an Android/Bionic PRoot executable using fork/execve, passes arguments without shell interpolation, binds the selected game root and app-private Wine prefix, and maps an executable relative to the complete game root. PRoot supplies the Box64 guest-library and executable search paths used by the successful CI Wine 11 smoke test (`BOX64_LD_LIBRARY_PATH` and `BOX64_PATH`); generic `LD_LIBRARY_PATH` is deliberately not set to avoid contaminating the native AArch64 glibc loader. The launcher imports the GitHub Actions artifact ZIP in one selection, creates a per-game Wine prefix directory, scans multiple EXE candidates and stores a multi-game library. The chain is PRoot -> glibc rootfs -> Box64 -> Wine -> game EXE. The Android PRoot host component is built from pinned Termux/Bionic sources by CI. The launch bridge enables PRoot's Android `--ashmem-memfd` extension. The produced PRoot ELF is validated for ARM64 and Android's linker, but device execution and the complete Box64/Wine chain remain untested on hardware.

References:
- https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux
- https://github.com/ptitSeb/box64/discussions/752

## Host compatibility adapter

The existing POSIX Box64 process adapter remains useful for host-side integration tests and compatible Linux environments. It validates absolute paths, executable permissions, existing Wine prefixes and environment overrides, then starts a child using fork/execve without shell interpolation. It does not establish Android Wine compatibility and is not used for Android game execution.

The app creates an empty prefix directory per game and passes it to Wine; Wine is expected to initialize it on first launch. Prefix architecture is supplied as metadata. The Proton mode accepts a Wine ELF from a Proton distribution; it does not invoke the Proton launcher or reproduce Steam's environment.

## Runtime Pack v2

The package installer expects four required roles:
- proot: Android-native ARM64/Bionic executable.
- rootfs: complete AArch64 Linux/glibc userspace tree under rootfs/.
- box64: metadata-only entrypoint pointing to an executable AArch64/glibc file owned by rootfs.
- wine: metadata-only entrypoint pointing to an executable x86_64 Linux file owned by rootfs.

The importer verifies an out-of-band archive SHA-256, manifest schema, target metadata, declared filesystem objects, payload sizes and SHA-256 values. Format v2 explicitly records regular files, directories, symlinks, hardlinks and POSIX permission bits. Symlink and hardlink targets are carried as ordinary ZIP payloads and restored into app-private staging storage with Android filesystem calls; they are never interpreted as ZIP symlink entries. The importer checks the PRoot/Box64/Wine ELF machine values and publishes the version folder only on success.

Owner/group IDs, device nodes, FIFOs, sockets and other special filesystem objects are not preserved. The builder rejects unsupported objects. No production runtime pack is published.

## Android path constraints

The launcher uses Android's Storage Access Framework to select a game folder and resolves primary shared-storage document IDs to host paths. Cloud providers, removable-storage providers and protected Android/data locations are not supported by this path bridge. The complete selected game root is bind-mounted, allowing executables in subdirectories to access neighboring data files. Android storage access, PRoot bind mounts, SELinux and execution permissions still require on-device validation.

## Subsystems

- Core: lifecycle, validated configuration, diagnostics and stable APIs.
- Host execution adapter: Box64 process invocation and process lifecycle for host tests/compatible Linux.
- Android runtime manager: archive integrity checks and private-storage installation.
- Android execution: PRoot invocation, rootfs bind mounts, game/prefix path mapping and process lifecycle; CI builds the pinned Android/Bionic PRoot host binary, while rootfs/Box64/Wine and hardware compatibility remain unverified.
- Graphics: Vulkan capability detection, Mali-first validation, generic Vulkan fallback.
- Android bridge: JNI registration, Java facade, process diagnostics and Vulkan summary.
- Performance telemetry: frame-time, CPU/GPU, memory, shader-stutter and thermal metrics (future).

## Mali policy

Query Vulkan features at runtime. Never force Turnip on Mali or bundle unverified drivers. Prefer the device's system Vulkan implementation and require explicit capability checks.

## Validation policy

Host unit tests verify state handling, input validation and process-control contracts. Android CI verifies ARM64 compilation and APK packaging. Runtime Pack tests validate file-integrity and ABI contracts using test ELF fixtures. None of these checks establish that a real Wine build, graphics stack or game is compatible. Actual game compatibility and performance require on-device testing.

## Container profiles (initial Android implementation)

The Android app now has a persistent container-profile store in
`ContainerManager`. The Runtime Pack remains app-wide and shared; each profile
has its own app-private Wine prefix at
`files/containers/<profile-id>/prefix`. Switching profiles switches the prefix
used by both Desktop and game launches. This matches Winlator's key isolation
boundary: shared runtime, independent Wine user environment.

Profile records persist a stable ID, display name, prefix path, Box64 preset,
graphics-driver preference, DirectX-wrapper preference, audio preference,
desktop dimensions and environment text. Creating a profile creates only its
prefix directory; Wine initializes that prefix on first launch. Removing a
profile removes its metadata only and deliberately preserves prefix files to
avoid accidental loss of registry state or installed components.


## Container runtime settings and isolation

Each Android container now persists an editable name, Box64 preset and display size.
The Box64 presets are applied to the actual Wine/Explorer launch path using a
NEX-managed file in the shared rootfs temporary directory:

- Stability: `BOX64_MAXCPU=2`
- Balanced: `BOX64_MAXCPU=4`
- Performance: `BOX64_MAXCPU=6`

NEX copies the system Box64 rcfile to
`/tmp/nex-container.box64rc`, changing only the `BOX64_MAXCPU` values inside
the single `[wine]` and `[wine64]` sections. It then supplies that fixed
managed path through `BOX64_RCFILE` for the container's Explorer and game
processes. First-run `wineboot --init` continues to use the separate
`/tmp/nex-box64-bootstrap.box64rc` with a four-core cap. The source rcfile
and other containers' launch settings are not modified.

Only those two exact NEX-managed rcfile paths are accepted by the PRoot
environment validator; arbitrary caller-supplied `BOX64_RCFILE` paths remain
rejected. Native tests cover both accepted paths and the arbitrary-path
rejection.

The container display setting supports Auto, 1280x720, 1024x768 and 960x540.
The selected profile dimensions are forwarded to the X Server display size.
Box64 presets and display dimensions take effect on the next launched session.

Graphics driver, DirectX wrapper and audio fields remain conservative defaults
(`AUTO` / `PULSE`) and are not presented as selectable working controls yet.
The Android Mali policy remains system-Vulkan-first; NEX must not force Turnip
on Mali or silently select an unverified translation driver.

## Per-container drive mappings

The Android container editor supports up to 16 additional folder mappings per
profile, using Windows drive letters `D:` through `Z:` (`C:` remains reserved
for the Wine system drive). The selected mapping list is stored with its
container profile and follows the active-container selection. Older profile
records without a `drives` field load with an empty mapping list.

The folder picker persists read permission and currently accepts folders that
can be resolved to a real path under Android's primary shared storage. Removable
USB volumes, cloud/document providers and paths without a direct host filesystem
path are explicitly unsupported. Before launch, the app checks that each folder
is still readable/searchable. PRoot independently revalidates the canonical
host directory, drive letter, uniqueness and mapping count, then bind-mounts it
at `/mnt/nex-drive-d` (or the matching lowercase letter) without invoking a
shell. After Wine prefix initialization, NEX creates the corresponding
`dosdevices/d:` symlink to that guest mount. Only symlinks that NEX recognizes
as its own are removed when a mapping is deleted; other Wine drive links are
preserved. Explorer and game processes receive the same per-container mounts.

## Per-game shortcut settings

Each entry in the game library can store independent shortcut overrides:
Box64 preset (INHERIT, Stability/2, Balanced/4 or Performance/6 workers),
desktop resolution (INHERIT, Auto, 1280x720, 1024x768 or 960x540),
one game argument per line, and environment entries in KEY=VALUE form.
The settings are persisted in the existing game-library JSON record; older
records without these keys continue to load with all settings inherited.

At launch, an inherited Box64 preset or resolution uses the active container's
value. A selected per-game preset/resolution is passed to the same launch session
without modifying the container profile. Per-game environment entries override
matching global environment keys; other global entries are preserved. Empty
per-game arguments inherit the general argument list. The app rejects malformed
or duplicate per-game environment names and prevents shortcut settings from
overriding NEX-managed paths and Wine/loader variables. These overrides affect
the selected shortcut session only; they do not rewrite another game's record
or the active container profile. A non-empty per-game argument list replaces the general argument list for that shortcut; an empty list inherits it. First-run Wine prefix initialization retains
its separate four-worker bootstrap setting.

This remains an incremental container implementation, not full Winlator parity.
Graphics/DX/audio preferences remain conservative metadata. Profile import/export,
prefix migration and reliable concurrent-session isolation remain follow-up work.
The current launcher runs one active session at a time.
