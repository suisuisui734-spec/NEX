# NEX Runtime Pack format

Runtime packs are ZIP containers with the .nexpak extension. Format v1 models the Android host and the Linux userspace as separate execution environments.

## Required execution architecture

The only supported design for the current Box64/Wine Linux runtime is:

Android app process (ARM64, Bionic)
  -> PRoot executable (ARM64, Bionic)
  -> AArch64 Linux rootfs (glibc)
  -> Box64 (AArch64 Linux/glibc host)
  -> Wine (x86_64 Linux guest)
  -> Windows executable

Do not build Box64 with the native Termux option and treat it as a general Wine host. The official Box64 compilation guide explicitly says its native Termux build is experimental and will not run Linux binaries. It documents the ARM64 build mode separately for use inside CHRoot/PRoot. See:
- https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md#for-termux
- https://github.com/ptitSeb/box64/discussions/752

A Bionic Android executable and an AArch64 glibc Linux executable are not interchangeable even though both use the AArch64 ELF machine type. The ELF machine check is only a first-level validation; the runtime linker, dynamic dependencies, Android syscalls and device behavior still need testing.

## Component contract

A pack must include all four required components:

- proot: the Android-native AArch64/Bionic PRoot executable. It is launched by the Android app process.
- rootfs: the complete Linux/glibc filesystem tree. It owns the files under rootfs/, including the Box64 executable, Wine distribution, dynamic linker, shared libraries, configuration and supporting data.
- box64: metadata-only entrypoint record. Its ELF must be AArch64 Linux/glibc and its entrypoint must refer to an executable file declared by the rootfs component.
- wine: metadata-only entrypoint record. Its ELF must be x86_64 Linux GNU and its entrypoint must refer to an executable file declared by the rootfs component.

The rootfs component must own the Box64 and Wine files. They must not be listed a second time in the metadata-only components.

The NEX app currently verifies and installs packages; the Android PRoot process bridge is not yet implemented. The app therefore keeps game launching disabled. A successful import is not evidence that the rootfs can already run a game.

## Archive layout and safety

The archive contains one root manifest.json and only the files declared by that manifest. Manifest file paths are canonical relative POSIX paths. Absolute paths, drive letters, backslashes, dot/dot-dot segments, duplicate files, symbolic-link ZIP entries, undeclared files and duplicate ZIP entries are rejected.

Every declared regular file records its exact expanded size, SHA-256 and executable flag. The Android installer verifies an independently supplied archive SHA-256 before opening the ZIP, validates the manifest and target, verifies every file hash during extraction, and checks the PRoot, Box64 and Wine ELF entrypoints. It extracts into app-private staging storage and publishes the version directory only after validation succeeds.

Important limitation: the current pack builder and installer accept regular files only. They do not yet preserve Linux rootfs symbolic links, ownership, device nodes or special files. A normal distribution rootfs commonly uses symbolic links, so a complete production rootfs pack cannot be claimed until a safe, tested rootfs archive/restore format is implemented. No distributable .nexpak is published by this milestone.

## Descriptor example

The builder descriptor template is tools/runtime-pack-descriptor.example.json. The rootfs component recursively owns the entire rootfs directory. Box64 and Wine metadata records contain empty files arrays and point at their entrypoints inside that tree. The PRoot component owns its Android-native files separately.

When the descriptor is built, tools/runtime_pack.py generates the file sizes and SHA-256 values in the final manifest. Replace all placeholder version strings with immutable upstream revisions before producing a release.

## Build and verify

Prepare a staging directory containing:
- a PRoot ARM64 Android/Bionic build in components/proot;
- a complete AArch64 Linux/glibc rootfs in rootfs, with Box64 at the descriptor's declared path and the Wine x86_64 distribution at its declared path.

The example descriptor uses recursive directory roots for PRoot and rootfs.

~~~sh
python tools/runtime_pack.py build \
  --descriptor tools/runtime-pack-descriptor.example.json \
  --root ./runtime-staging \
  --output ./nex-runtime-arm64.nexpak
~~~

The builder validates the descriptor, hashes every regular file, creates the archive, reopens it, validates all file hashes and checks that PRoot and Box64 are AArch64 ELF while Wine is x86_64 ELF.

To verify an existing release package:

~~~sh
python tools/runtime_pack.py verify \
  --package ./nex-runtime-arm64.nexpak \
  --expected-sha256 <trusted-release-sha256>
~~~

The archive digest must be published separately from the archive (for example in signed release metadata or a trusted catalog). A manifest checksum alone does not authenticate a publisher because an attacker could replace both the archive and its manifest. NEX does not yet have a signed runtime catalog, so the app asks the user to enter the independently obtained digest.

## Installer limits

- Maximum compressed archive size: 2 GiB.
- Maximum expanded package size: 3 GiB.
- Maximum individual file size: 1 GiB.
- Maximum manifest size: 256 KiB.
- Required components: PRoot, rootfs, Box64 and Wine.
- Installation is into app-private storage.
- No runtime download, signed catalog, Wine prefix creation/repair, PRoot launch bridge, DXVK/VKD3D activation or Steam/Proton bootstrap is implemented.
- A matching checksum and ELF machine value are necessary but not sufficient for runtime compatibility.
