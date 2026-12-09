# NEX Runtime Pack format

Runtime packs are ZIP containers with the .nexpak extension. The format separates the native Android host runtime from the x86-64 Linux guest runtime used by Box64.

## Compatibility model

- Pack target: Android arm64-v8a, Bionic, Android API 26 or newer.
- box64: host-native 64-bit AArch64 ELF, built for the Android/Bionic environment.
- wine: x86-64 Linux GNU ELF, executed as a guest program through Box64. The selected Wine build should be a WoW64 build when a 32-bit Windows prefix is expected to work without Box86.
- dxvk and vkd3d-proton: optional data-only components. They do not become active until NEX adds matching graphics/runtime integration.

Do not substitute a desktop Linux AArch64 Box64 binary for the Android/Bionic host build. Do not mark ARM64 Wine as an x86-64 guest binary. The installer validates ELF class, endianness and machine type for the two entrypoints; it cannot prove that every dynamic dependency, syscall, Wine component or Android linker interaction is compatible.

## Archive layout

The archive contains one root manifest.json and only the files declared by that manifest. The manifest paths are relative POSIX paths. Absolute paths, drive letters, backslashes, dot and dot-dot segments, duplicate files, symbolic links, undeclared files and duplicate ZIP entries are rejected.

Every declared file records its exact expanded size, SHA-256 and executable flag. The installer verifies the archive digest before reading it, then verifies every member while extracting it into a staging directory inside the app's private files area. The completed directory is published only after all file and ELF checks pass.

## Manifest shape

The following is a structural example. Replace the version labels and file list with real, immutable upstream builds before packaging.

~~~json
{
  "format": "nex-runtime-pack",
  "format_version": 1,
  "pack_id": "nex-android-arm64",
  "version": "0.1.0",
  "target": {
    "os": "android",
    "abi": "arm64-v8a",
    "libc": "bionic",
    "min_api": 26
  },
  "components": [
    {
      "id": "box64",
      "kind": "box64",
      "version": "upstream-pinned-build",
      "required": true,
      "execution": "host-native",
      "host_abi": "arm64-v8a",
      "libc": "bionic",
      "entrypoint": "components/box64/bin/box64",
      "files": [
        {
          "path": "components/box64/bin/box64",
          "executable": true
        },
        {
          "path": "components/box64/share/box64.box64rc",
          "executable": false
        }
      ]
    },
    {
      "id": "wine",
      "kind": "wine-wow64",
      "version": "upstream-pinned-build",
      "required": true,
      "execution": "box64-guest",
      "guest_abi": "x86_64-linux-gnu",
      "entrypoint": "components/wine/bin/wine64",
      "files": [
        {
          "path": "components/wine/bin/wine64",
          "executable": true
        },
        {
          "path": "components/wine/lib/wine/x86_64-unix/ntdll.so",
          "executable": false
        }
      ]
    }
  ]
}
~~~

This is a pack-builder descriptor. tools/runtime_pack.py build reads the source paths beneath a staging root and generates size_bytes and sha256 for every file. Those generated fields are required in the final archive manifest. For large runtime trees, a component may use a root directory instead of a files array; the builder recursively includes regular files under that directory, preserves executable-bit metadata, and marks the declared entrypoint executable. See tools/runtime-pack-descriptor.example.json.

Format version 1 accepts only the required Box64 and Wine components. DXVK and VKD3D-Proton are intentionally not accepted yet: the graphics integration and device validation must exist before those payloads can be activated.

## Build and verify

Prepare a staging directory that already contains the Android/Bionic Box64 build and the x86-64 Wine guest runtime, including every required runtime library and data file. Create a descriptor JSON using the manifest shape above; file records in the descriptor need only path and executable.

~~~sh
python tools/runtime_pack.py build \
  --descriptor runtime-pack-descriptor.json \
  --root ./runtime-staging \
  --output ./nex-runtime-arm64.nexpak
~~~

The command builds the ZIP, reopens it, validates component metadata and file checksums, checks both ELF machine types, and prints the resulting archive SHA-256. Publish that archive digest separately with the release (for example, in signed release metadata or a trusted catalog).

To verify an existing release package:

~~~sh
python tools/runtime_pack.py verify \
  --package ./nex-runtime-arm64.nexpak \
  --expected-sha256 <trusted-release-sha256>
~~~

The Android app requires the same independently obtained 64-character digest. A checksum stored only inside the archive is not publisher authentication: an attacker able to replace the archive could replace its manifest too. NEX currently has no signed runtime catalog, so importing a package requires the user to supply the release digest from a trusted channel.

## Installer limits

- Maximum compressed archive size: 2 GiB.
- Maximum expanded package size: 3 GiB.
- Maximum individual file size: 1 GiB.
- Maximum manifest size: 256 KiB.
- Required components: Box64 and Wine.
- Installation is into app-private storage; it does not write to shared storage.
- The current manager does not download packages, create or repair Wine prefixes, configure DXVK/VKD3D, or set up Steam/Proton launch environments.
- The presence of a valid ELF header and matching checksum is necessary but not sufficient for execution. Dynamic libraries, Bionic compatibility, Android execution policy and device-specific Vulkan capabilities still need runtime testing.
