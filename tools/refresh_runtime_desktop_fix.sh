#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
WORKSPACE="${GITHUB_WORKSPACE:-${REPO_ROOT}}"
ARTIFACTS="${NEX_RUNTIME_ARTIFACTS:-${WORKSPACE}/build/runtime-artifacts}"
ROOTFS_BUILD="${NEX_ROOTFS_BUILD_DIR:-${WORKSPACE}/build/nex-debian-bookworm-glibc-arm64}"
STAGE="${WORKSPACE}/build/nex-runtime-refresh-staging"
OLD="${WORKSPACE}/build/nex-runtime-refresh-old"
OUTPUT_DIR="${WORKSPACE}/build/nex-runtime-refresh-output"
ROOTFS_ART="${ARTIFACTS}/nex-rootfs-bookworm-box64-arm64"
WINE_ART="${ARTIFACTS}/nex-wine-11-wow64-x86_64"
PROOT_ART="${ARTIFACTS}/nex-proot-android-arm64"
ROOTFS="${STAGE}/rootfs"

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
for tool in tar zstd sha256sum readelf python3 chroot; do
  command -v "$tool" >/dev/null || fail "Missing tool: $tool"
done

ROOTFS_ARCHIVE="${ROOTFS_ART}/nex-rootfs-bookworm-box64-arm64.tar.zst"
WINE_ARCHIVE="${WINE_ART}/nex-wine-11-wow64-x86_64.tar.zst"
[[ -s "$ROOTFS_ARCHIVE" ]] || fail "Existing composed rootfs artifact is missing."
[[ -s "${ROOTFS_ARCHIVE}.sha256" ]] || fail "Existing rootfs checksum is missing."
[[ -s "$WINE_ARCHIVE" ]] || fail "Existing Wine overlay is missing."
[[ -s "${WINE_ARCHIVE}.sha256" ]] || fail "Existing Wine checksum is missing."
[[ -s "${PROOT_ART}/bin/proot" && -s "${PROOT_ART}/SHA256SUMS" ]] ||
  fail "Existing Android PRoot component is missing."

(cd "$ROOTFS_ART" && sha256sum --check "$(basename "$ROOTFS_ARCHIVE").sha256")
(cd "$WINE_ART" && sha256sum --check "$(basename "$WINE_ARCHIVE").sha256")
(cd "$PROOT_ART" && sha256sum --check SHA256SUMS)

[[ -d "${ROOTFS_BUILD}/rootfs" ]] || fail "Fresh Debian rootfs has not been built."
rm -rf -- "$STAGE" "$OLD" "$OUTPUT_DIR"
mkdir -p "$STAGE" "$OLD" "$OUTPUT_DIR"

# Reuse the already-built Box64 overlay from the prior composed rootfs.
# Only the Debian base dependency set changes; Box64, Wine and PRoot are reused.
tar --zstd --no-same-owner -xf "$ROOTFS_ARCHIVE" -C "$OLD"
OLD_ROOTFS="${OLD}/rootfs"
[[ -x "${OLD_ROOTFS}/usr/local/bin/box64" ]] || fail "Reusable Box64 binary is absent."
[[ -f "${OLD_ROOTFS}/etc/box64.box64rc" ]] || fail "Reusable Box64 config is absent."
[[ -d "${OLD_ROOTFS}/usr/lib/box64-x86_64-linux-gnu" ]] ||
  fail "Reusable Box64 x86_64 library directory is absent."

cp -a "${ROOTFS_BUILD}/rootfs" "$ROOTFS"
mkdir -p "$ROOTFS/etc" "$ROOTFS/usr/local/bin" "$ROOTFS/usr/lib"
cp -a "${OLD_ROOTFS}/usr/local/bin/box64" "$ROOTFS/usr/local/bin/"
cp -a "${OLD_ROOTFS}/etc/box64.box64rc" "$ROOTFS/etc/"
python3 tools/patch_box64_mobile_profile.py "$ROOTFS/etc/box64.box64rc" \
  --max-cpu 8 | tee "$OUTPUT_DIR/mobile-box64-profile.txt"
cp -a "${OLD_ROOTFS}/usr/lib/box64-x86_64-linux-gnu" "$ROOTFS/usr/lib/"

# The new ARM64 rootfs must contain the native libraries Box64 reports missing.
for library in \
  "$ROOTFS/usr/lib/aarch64-linux-gnu/libfreetype.so.6" \
  "$ROOTFS/usr/lib/aarch64-linux-gnu/libfontconfig.so.1" \
  "$ROOTFS/usr/lib/aarch64-linux-gnu/libXxf86vm.so.1"; do
  [[ -e "$library" ]] || fail "Required ARM64 guest library is missing: $library"
done
[[ -d "$ROOTFS/usr/share/fonts/truetype/dejavu" ]] ||
  fail "DejaVu fallback fonts are missing from the refreshed rootfs."
[[ -d "$ROOTFS/tmp" ]] || fail "Guest /tmp is missing."
chmod 1777 "$ROOTFS/tmp"

# Validate Box64 against the new rootfs loader before adding the Wine overlay.
readelf -h "$ROOTFS/usr/local/bin/box64" | grep -Eq 'Machine:[[:space:]]+AArch64' ||
  fail "Reusable Box64 binary is not AArch64."
readelf -l "$ROOTFS/usr/local/bin/box64" | grep -Fq '/lib/ld-linux-aarch64.so.1' ||
  fail "Reusable Box64 binary has an unexpected dynamic loader."
chroot "$ROOTFS" /lib/ld-linux-aarch64.so.1 --list /usr/local/bin/box64

# Build a staging tree using the existing Wine and PRoot artifacts.
mkdir -p "$STAGE/components/proot"
cp -a "$PROOT_ART/." "$STAGE/components/proot/"
chmod 0755 "$STAGE/components/proot/bin/proot"
tar --zstd --no-same-owner --keep-directory-symlink -xf "$WINE_ARCHIVE" -C "$STAGE"

[[ -x "$STAGE/components/proot/bin/proot" ]] || fail "PRoot is not executable in staging."
[[ -x "$ROOTFS/usr/local/bin/box64" ]] || fail "Box64 is not executable in staging."
[[ -x "$ROOTFS/opt/wine/bin/wine" ]] || fail "Wine entrypoint is not executable in staging."

echo "Checking refreshed guest dependencies:"
find "$ROOTFS/usr/lib/aarch64-linux-gnu" -maxdepth 1 \
  \( -name 'libfreetype.so.6*' -o -name 'libfontconfig.so.1*' -o -name 'libXxf86vm.so.1*' \) -print

# The existing Wine/Box64 pair must still launch against the updated native library set.
set +e
env -i HOME=/root TMPDIR=/tmp PATH=/opt/wine/bin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
  BOX64_LOG=1 BOX64_NOBANNER=1 \
  BOX64_LD_LIBRARY_PATH=/usr/lib/box64-x86_64-linux-gnu:/lib/x86_64-linux-gnu:/usr/lib/x86_64-linux-gnu:/opt/wine/lib/wine/x86_64-unix:/opt/wine/lib \
  BOX64_PATH=/opt/wine/bin:/usr/local/bin:/usr/bin:/bin WINEDEBUG=-all \
  chroot "$ROOTFS" /usr/local/bin/box64 /opt/wine/bin/wine --version \
  2>&1 | tee "$OUTPUT_DIR/wine-box64-smoke.txt"
SMOKE_STATUS=${PIPESTATUS[0]}
set -e
[[ "$SMOKE_STATUS" -eq 0 ]] || fail "Wine through Box64 exited with status $SMOKE_STATUS."
grep -Fq 'wine-11.0' "$OUTPUT_DIR/wine-box64-smoke.txt" ||
  fail "Wine version smoke test did not report Wine 11.0."
grep -Fq 'emulating 8 cores' "$OUTPUT_DIR/wine-box64-smoke.txt" ||
  fail "Box64 did not apply the NEX eight-core Wine profile."

# Record the refreshed runtime package with actual filesystem objects and metadata.
python3 - "$OUTPUT_DIR/runtime-pack-descriptor.json" \
  "$STAGE/components/proot/metadata.json" \
  "${ROOTFS_BUILD}/rootfs-manifest.json" \
  "$WINE_ART/wine-component.json" <<'PY'
import json, sys
out_path, proot_path, rootfs_path, wine_path = sys.argv[1:]
with open(proot_path, encoding="utf-8") as f:
    proot = json.load(f)
with open(rootfs_path, encoding="utf-8") as f:
    rootfs = json.load(f)
with open(wine_path, encoding="utf-8") as f:
    wine = json.load(f)
descriptor = {
    "pack_id": "nex-android-arm64",
    "version": "0.13.5",
    "target": {
        "os": "android", "abi": "arm64-v8a", "host_libc": "bionic",
        "runtime_libc": "glibc", "min_api": 26
    },
    "components": [
        {
            "id": "proot", "kind": "proot-android",
            "version": proot["component_version"], "required": True,
            "execution": "android-native", "host_abi": "arm64-v8a",
            "libc": "bionic", "root": "components/proot",
            "entrypoint": "components/proot/bin/proot"
        },
        {
            "id": "rootfs", "kind": "linux-glibc-rootfs",
            "version": "bookworm-20261210-font-stack-box64-0.4.5-mobilecpu8",
            "required": True, "execution": "rootfs-data", "root": "rootfs"
        },
        {
            "id": "box64", "kind": "box64", "version": "0.4.5",
            "required": True, "execution": "proot-host",
            "host_abi": "aarch64-linux-gnu", "libc": "glibc",
            "entrypoint": "rootfs/usr/local/bin/box64", "files": []
        },
        {
            "id": "wine", "kind": "wine-wow64", "version": wine["version"],
            "required": True, "execution": "box64-guest",
            "guest_abi": "x86_64-linux-gnu",
            "entrypoint": "rootfs/opt/wine/bin/wine", "files": []
        }
    ]
}
with open(out_path, "w", encoding="utf-8", newline="\n") as f:
    json.dump(descriptor, f, indent=2, sort_keys=True)
    f.write("\n")
PY

python3 tools/runtime_pack.py build \
  --descriptor "$OUTPUT_DIR/runtime-pack-descriptor.json" \
  --root "$STAGE" \
  --output "$OUTPUT_DIR/nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak" \
  | tee "$OUTPUT_DIR/runtime-pack-build-report.txt"
DIGEST="$(sha256sum "$OUTPUT_DIR/nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak" | awk '{print $1}')"
printf '%s  %s\n' "$DIGEST" "nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak" \
  > "$OUTPUT_DIR/nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak.sha256"
python3 tools/runtime_pack.py verify \
  --package "$OUTPUT_DIR/nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak" \
  --expected-sha256 "$DIGEST" | tee "$OUTPUT_DIR/runtime-pack-verify-report.txt"

sha256sum "$ROOTFS/usr/lib/aarch64-linux-gnu/libfreetype.so.6" \
  "$ROOTFS/usr/lib/aarch64-linux-gnu/libfontconfig.so.1" \
  "$ROOTFS/usr/lib/aarch64-linux-gnu/libXxf86vm.so.1" \
  > "$OUTPUT_DIR/native-library-checksums.txt"

printf 'Refreshed NEX runtime pack 0.13.5 with the Wine virtual-desktop redraw fix.\n'
printf 'Package: %s\n' "$OUTPUT_DIR/nex-android-arm64-wine11-wow64-mobilecpu8-desktopfix.nexpak"
printf 'SHA-256: %s\n' "$DIGEST"
