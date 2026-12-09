# NEX Linux/glibc ARM64 rootfs

## Purpose

This is the Linux guest filesystem entered after the Android/Bionic PRoot host starts. It is not an Android root filesystem and it is not a complete Windows-game runtime.

The build runs on a native AArch64 GitHub Actions runner, so guest ARM64 programs execute directly during bootstrap and smoke tests. GitHub lists \`ubuntu-24.04-arm\` as an ARM64 hosted runner for public repositories:
https://docs.github.com/en/actions/reference/runners/github-hosted-runners#standard-github-hosted-runners-for-public-repositories

## Pinned base

- Debian 12 Bookworm, ARM64, \`minbase\`.
- Snapshot: \`20261209T000000Z\`.
- glibc dynamic loader: \`/lib/ld-linux-aarch64.so.1\`.
- Source lock: \`tools/glibc-rootfs-source.lock.json\`.
- Builder: \`tools/build_glibc_rootfs.sh\`.
- Workflow: \`NEX Linux glibc RootFS ARM64\`.

Debian describes its snapshot service as a timestamped historical package archive:
https://snapshot.debian.org/

Bookworm is retained as a conservative compatibility baseline rather than silently following the newest Debian suite. The actual package versions are recorded and hashed in \`rootfs-packages.tsv\` and \`rootfs-manifest.json\`.

## Build locally

Run on a native ARM64 Debian/Ubuntu host:

\`\`\`sh
sudo apt-get update
sudo apt-get install -y debootstrap debian-archive-keyring zstd binutils
bash tools/build_glibc_rootfs.sh
\`\`\`

The script checks the host architecture, verifies the Debian archive keyring, bootstraps only from the pinned snapshot, executes the guest shell and glibc loader, checks AArch64 ELF metadata and package architectures, removes only the standard character devices in guest `/dev` that are replaced by NEX's Android `/dev` bind mount, and rejects all other special filesystem objects unsupported by Runtime Pack v2.

The output directory is:

\`\`\`text
build/nex-debian-bookworm-glibc-arm64/
  rootfs/
  nex-debian-bookworm-glibc-arm64.tar.zst
  nex-debian-bookworm-glibc-arm64.tar.zst.sha256
  rootfs-manifest.json
  rootfs-packages.tsv
\`\`\`

The archive contains a top-level \`rootfs/\` and preserves links, executable bits and directory structure. It is an intermediate rootfs input, not a \`.nexpak\`.

## Graphics policy

The base includes Debian's \`libvulkan1\` loader only. It does not include Mesa, Turnip or a Mali userspace driver. A generic Linux Vulkan loader does not expose Android's vendor Mali Vulkan implementation to glibc applications. Driver access and the Android/guest graphics bridge remain separate work.

## Box64 guest component build

\`tools/box64-source.lock.json\` pins the upstream Box64 revision selected for the next build. Upstream's generic Linux ARM64 build uses \`ARM_DYNAREC=ON\`; the same guide distinguishes this from native Termux mode, which it labels experimental and says does not run Linux binaries:
https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md

The Box64 component is built separately inside a Debian Bookworm ARM64 environment, matching the rootfs glibc ABI baseline. The build verifies the AArch64 ELF interpreter, all dynamic dependencies and the maximum required GLIBC symbol version before packaging an overlay under `rootfs/usr/local/bin`, `rootfs/etc` and `rootfs/usr/lib/box64-x86_64-linux-gnu`. See `tools/build_box64_linux.sh` and the `NEX Box64 Linux ARM64 glibc` workflow.

## Not included

- x86_64 Wine and its guest dependencies.
- 32-bit x86 compatibility libraries.
- Wine prefix, DXVK/VKD3D or Vulkan driver bridge.
- Mali game validation, physical-device execution tests or performance measurements.

The rootfs and Box64 artifacts are separate build outputs at this point. They still require overlay integration, a Wine x86_64 build and device testing before a Windows game can launch.
