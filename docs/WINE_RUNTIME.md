# NEX Wine 11 WoW64 guest component

NEX pins upstream Wine 11.0 stable as its initial x86_64 Linux guest runtime. The build uses `--enable-archs=i386,x86_64`, so the Wine process is x86_64 Linux while the PE runtime includes both i386 and x86_64 Windows modules.

The source is downloaded from WineHQ and checked against the SHA-256 in `tools/wine-source.lock.json`. The build runs inside Debian 12 Bookworm amd64 (glibc 2.36), matching the ARM64 rootfs ABI baseline. It stages Wine under `rootfs/opt/wine` and gathers the recursive x86_64 ELF dependency closure.

The `NEX Runtime Integration` workflow runs after a successful pinned Box64 build. It builds the composed rootfs, Wine 11 WoW64, Android/Bionic PRoot, and then attempts a complete `.nexpak` build and verification.

## Scope and limitations

The Wine entrypoint is `rootfs/opt/wine/bin/wine`. The runtime-pack verifier confirms that PRoot is AArch64, Box64 is AArch64, and Wine is x86_64. These checks do not prove that a Windows game launches on Android.

The graphics bridge, Mali driver handoff, Android display/input/audio path, Wine prefix creation, DXVK/VKD3D and physical-device game testing remain unverified. No FPS or frame-time claim is made.

Wine 11.0 release announcement: https://www.winehq.org/announce/11.0