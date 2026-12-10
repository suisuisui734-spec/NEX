# NEX Runtime Pack format v2

Runtime packs are ZIP containers with the `.nexpak` extension. Format v2 models the Android host, the Linux userspace and the filesystem object types separately.

## Required execution architecture

```text
Android app process (ARM64, Bionic)
  -> PRoot executable (ARM64, Bionic)
  -> AArch64 Linux rootfs (glibc)
  -> Box64 (AArch64 Linux/glibc host)
  -> Wine (x86_64 Linux guest)
  -> Windows executable
```

Do not treat a native-Termux Box64 build as a general Wine host. The upstream Box64 compile guide labels the native Termux build experimental and distinguishes builds intended for CHRoot/PRoot environments:
- https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux
- https://github.com/ptitSeb/box64/discussions/752

The same AArch64 ELF machine value does not make Bionic and glibc binaries interchangeable. ELF checks are only a first validation step; loader dependencies, syscalls, PRoot behavior and device compatibility still require testing.

## Component contract

A pack has four required components:

- `proot`: Android-native AArch64/Bionic executable.
- `rootfs`: complete AArch64 Linux/glibc tree under `rootfs/`, including the dynamic linker, shared libraries, Box64 and Wine.
- `box64`: metadata-only entrypoint pointing to an executable AArch64/glibc file owned by rootfs.
- `wine`: metadata-only entrypoint pointing to an executable x86_64 Linux file owned by rootfs.

The rootfs component declares `filesystem_format: "nex-fs-objects-v1"`. Box64 and Wine metadata components contain empty `files` arrays and point to regular executable entries inside rootfs.

## Intermediate Debian glibc rootfs artifact

The \`NEX Linux glibc RootFS ARM64\` workflow creates a timestamp-pinned Debian Bookworm ARM64/glibc rootfs as a deterministic \`.tar.zst\`. It is a bootstrap input for the \`rootfs/\` directory described above, not a complete .nexpak or installable runtime pack.

The base artifact includes an exact package inventory, SHA-256 manifest and archive digest. CI executes the guest shell and dynamic loader on a native ARM64 runner, checks the AArch64 ELF interpreter, omits only the standard guest `/dev` character devices covered by NEX's Android `/dev` bind mount, and rejects all other unsupported special filesystem objects. This bootstrap archive intentionally does not contain Box64 or Wine. Box64 is built as a separate rootfs overlay by `NEX Box64 Linux ARM64 glibc`; Wine 11 WoW64 is built as a separate x86_64 guest overlay by `NEX Runtime Integration`.

## Box64 Linux/glibc ARM64 overlay

The `NEX Box64 Linux ARM64 glibc` workflow builds the pinned upstream Box64 source in Debian Bookworm ARM64, not on the Ubuntu runner host. It enables `ARM64`, `ARM_DYNAREC` and `BAD_SIGNAL`, disables Box32, checks that the output is AArch64 ELF64 with `/lib/ld-linux-aarch64.so.1`, runs `box64 --version` and `box64 --help`, checks `ldd`, and verifies that all required GLIBC symbol versions fit the Bookworm 2.36 ABI baseline.

The artifact contains a rootfs overlay:
- `rootfs/usr/local/bin/box64`
- `rootfs/etc/box64.box64rc`
- `rootfs/usr/lib/box64-x86_64-linux-gnu/` (upstream guest support libraries)

It deliberately does not include the upstream binfmt_misc registration file because the NEX PRoot adapter launches Box64 explicitly with an argv array. This is only the Box64 component overlay. The runtime integration workflow separately builds Wine 11 WoW64, merges Box64 into the ARM64/glibc rootfs, and then assembles the Runtime Pack.
## Runtime integration validation

The `NEX Runtime Integration` workflow runs only after a successful pinned Box64 build. Each job checks out the exact triggering commit SHA so its source and downloaded artifacts cannot drift across commits. Before the Wine compile, CI runs `bash -n` against every shell build script, compiles the Python tools, and executes the Runtime Pack contract tests.

The integration job verifies the SHA-256 files for the Box64, rootfs, Wine and PRoot artifacts before extraction. On a native ARM64 runner it composes the complete guest rootfs and attempts to execute `box64 /opt/wine/bin/wine --version` inside that rootfs. Only after that smoke test does it build and verify the `.nexpak`. Passing this workflow proves the specific CI build and package checks; it does not prove Android-device launch or game compatibility.

## Filesystem object model

Every object record contains:
- `path`: canonical relative POSIX path.
- `type`: `regular`, `directory`, `symlink` or `hardlink`.
- `mode`: POSIX permission bits (0o000–0o777).
- `size_bytes` and `sha256`: exact stored payload size and digest.
- `executable`: true only for regular executable files.
- `link_target`: required for symlink and hardlink records.

Regular files are stored as ordinary ZIP entries. Directory records are empty ZIP directory entries. Symlink payloads contain the exact UTF-8 target string; hardlink payloads contain the target rootfs path. Neither is encoded as a ZIP-level symlink. This avoids archive readers silently flattening Linux links into regular files.

The installer verifies object type, size, metadata and payload hash before creating any link. It creates directories and regular files under a private staging directory, restores symlinks with `Os.symlink`, restores hardlinks with `Os.link`, and applies permission bits with `Os.chmod`. Parent paths are checked to prevent extraction through an earlier symlink. Hardlink targets must resolve to a declared regular file within rootfs and are processed after regular files.

Owner/group IDs, device nodes, FIFOs, sockets, capabilities, extended attributes and other special filesystem metadata are not represented. The builder rejects special filesystem objects instead of flattening them. This format is suitable for regular distribution rootfs trees that do not require those special objects; it is not a bit-for-bit filesystem image.

## Archive safety

The archive contains one root `manifest.json` and only declared objects. Paths must be canonical, relative POSIX paths. Absolute paths, drive letters, backslashes, dot/dot-dot segments, duplicate or colliding paths, undeclared files, duplicate ZIP entries and ZIP-level symlink entries are rejected.

The Android installer verifies an independently supplied archive SHA-256 before opening the ZIP, validates manifest and target metadata, checks every object hash, then checks PRoot (AArch64), Box64 (AArch64) and Wine (x86_64) ELF entrypoints. Before publishing the staging directory, it also validates the ARM64 glibc loader, x86_64 glibc loader, Box64 configuration/support libraries, Wine x86_64 Unix libraries, the required i386/x86_64 WoW64 PE builtin modules, guest mount directories and writable `/tmp`. The same layout preflight runs again immediately before an Android desktop/game session. These checks catch missing files and broken package layouts; they do not prove syscall, driver or game compatibility on a physical device.

The archive digest must be supplied separately through a trusted release channel. A checksum inside an untrusted archive cannot authenticate its publisher. NEX does not yet have a signed runtime catalog.

## Android PRoot launch contract

The Android process adapter launches PRoot directly with an argv array and no shell. It binds:
- `/dev`, `/proc` and `/sys`;
- the complete selected host game root to `/mnt/nex-game`;
- the per-game app-private Wine prefix to `/mnt/nex-prefix`.

It then runs Box64, Wine and the executable path relative to `/mnt/nex-game`, including nested paths such as `/mnt/nex-game/bin/game.exe`. This keeps sibling game data and DLLs visible. The launcher creates a prefix directory before first launch; Wine's first-run initialization still needs device validation. The guest environment sets `WINEPREFIX=/mnt/nex-prefix`, `WINEARCH`, `WINEDEBUG=-all`, `HOME=/root` and `TMPDIR=/tmp`. It also sets `BOX64_LD_LIBRARY_PATH` to the x86_64 guest support libraries and Wine libraries, and `BOX64_PATH` to the guest executable directories, matching the successful CI Wine 11 smoke-test environment. Generic `LD_LIBRARY_PATH` is not set, because x86_64 paths must not leak into the native AArch64 Box64 host loader. User overrides cannot replace the prefix or runtime-critical Box64 paths.

The PRoot bridge and Android UI controls are implemented and covered by host tests/Android compilation. The CI workflow `NEX PRoot Android ARM64` also cross-builds the Termux Android/Bionic PRoot source port from pinned archives, statically links its build-time talloc and libandroid-shmem dependencies, and checks the output ELF class, machine, Android interpreter and dynamic dependency list. That artifact is only the PRoot host component; it is not a complete .nexpak. It does not include the Linux/glibc rootfs, Box64 or Wine, and it has not yet been installed and run on a physical device.

## Build and verify

Prepare a staging directory containing:
- the CI-built PRoot ARM64 Android/Bionic executable in `components/proot`;
- a full AArch64 Linux/glibc tree under `rootfs`, with Box64 and Wine entrypoints at the descriptor's declared paths.

The builder recursively scans the PRoot and rootfs directories without following symlink directories, records object metadata, and refuses unsupported special files.

```sh
python tools/runtime_pack.py build \
  --descriptor tools/runtime-pack-descriptor.example.json \
  --root ./runtime-staging \
  --output ./nex-runtime-arm64.nexpak
```

Verify an existing package:

```sh
python tools/runtime_pack.py verify \
  --package ./nex-runtime-arm64.nexpak \
  --expected-sha256 <trusted-release-sha256>
```

## Limits

- Maximum compressed archive size: 2 GiB.
- Maximum expanded payload size: 3 GiB.
- Maximum individual payload size: 1 GiB (link payloads are capped at 4 KiB).
- Maximum manifest size: 8 MiB; the manifest is serialized as compact UTF-8 JSON to fit full rootfs and Wine file inventories.
- Required components: PRoot, rootfs, Box64 and Wine.
- Install destination: app-private storage.
- Not implemented: signed runtime catalog, download/update manager, Wine prefix repair/reset, full Steam/Proton bootstrap, DXVK/VKD3D integration or Mali game validation. The artifact ZIP importer reads the .nexpak and matching .sha256 sidecar from the Actions artifact; that sidecar detects corruption but is not a publisher signature.
- A matching checksum and ELF machine value are necessary but not sufficient for runtime compatibility.
