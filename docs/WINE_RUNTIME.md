# NEX Wine 11 WoW64 guest component

## Android Wine prefix and session safeguards

The Android desktop activity runs `wineboot --init` when a container prefix is missing or structurally incomplete, then checks the resulting prefix before launching Explorer or a Windows executable. If the prefix is already structurally healthy but only the NEX initialization marker is missing, NEX restores the marker without rerunning `wineboot`. The prefix health check requires non-empty `system.reg` and `user.reg`, `drive_c/windows/system32`, a `dosdevices` directory, and a `dosdevices/c:` symbolic link that resolves back to that prefix's own `drive_c`. A successful `wineboot` exit code alone is not treated as proof of a usable prefix. If the structure is incomplete, NEX stops before launching the game and records the reason in the session log. The initialization marker is written only after the structural checks pass.

The Android desktop activity also holds an app-private exclusive session lock for the lifetime of its session. This prevents a second desktop/game activity from concurrently changing the shared rootfs temporary Box64 configuration or the shared X11 socket path. During activity teardown, each tracked PRoot process first receives SIGTERM and is waited on; native process-handle destruction performs a bounded SIGTERM/SIGKILL escalation before the session lock is released. Abrupt Android process termination releases the OS file lock. Game launch and completion diagnostics record the executable path, working directory, argument count, mapped-drive count, launch error and exit/signal status without dumping environment values.

These checks prevent known invalid-prefix and concurrent-session cases. They do not prove that a specific Windows executable, graphics path or game is compatible on physical Android hardware.

NEX pins upstream Wine 11.0 stable as its initial x86_64 Linux guest runtime. The build uses `--enable-archs=i386,x86_64`, so the Wine process is x86_64 Linux while the PE runtime includes both i386 and x86_64 Windows modules.

The source is downloaded from WineHQ and checked against the SHA-256 in `tools/wine-source.lock.json`. The build runs inside Debian 12 Bookworm amd64 (glibc 2.36), matching the ARM64 rootfs ABI baseline. It stages Wine under `rootfs/opt/wine` and gathers the recursive x86_64 ELF dependency closure.

The `NEX Runtime Integration` workflow runs after a successful pinned Box64 build. It builds the composed rootfs, Wine 11 WoW64, Android/Bionic PRoot, and then attempts a complete `.nexpak` build and verification.

## Scope and limitations

The Wine entrypoint is `rootfs/opt/wine/bin/wine`. The runtime-pack verifier confirms that PRoot is AArch64, Box64 is AArch64, and Wine is x86_64. These checks do not prove that a Windows game launches on Android.

The graphics bridge, Mali driver handoff, Android display/input/audio path, Wine prefix creation, DXVK/VKD3D and physical-device game testing remain unverified. No FPS or frame-time claim is made.

Wine 11.0 release announcement: https://www.winehq.org/announce/11.0