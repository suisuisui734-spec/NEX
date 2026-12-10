#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
OUT_DIR="${NEX_ROOTFS_BUILD_DIR:-${REPO_ROOT}/build/nex-debian-bookworm-glibc-arm64}"
ROOTFS="${OUT_DIR}/rootfs"
SUITE="bookworm"
SNAPSHOT="20261209T000000Z"
MIRROR="https://snapshot.debian.org/archive/debian/${SNAPSHOT}"
ARCHIVE="${OUT_DIR}/nex-debian-bookworm-glibc-arm64.tar.zst"
PACKAGE_LIST="${OUT_DIR}/rootfs-packages.tsv"
KEYRING="/usr/share/keyrings/debian-archive-keyring.gpg"

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
case "${OUT_DIR}" in "${REPO_ROOT}"/build/*) ;; *) fail "Build output must stay under repository build/";; esac
[[ "$(dpkg --print-architecture)" == arm64 ]] || fail "Builder must run on native ARM64."
[[ "$(uname -m)" == aarch64 ]] || fail "Expected AArch64; emulated bootstrap is not allowed."
command -v debootstrap >/dev/null || fail "debootstrap is missing."
command -v readelf >/dev/null || fail "binutils/readelf is missing."
command -v zstd >/dev/null || fail "zstd is missing."
[[ -r "${KEYRING}" ]] || fail "Debian archive keyring is missing."

SUDO=()
if [[ "${EUID}" -ne 0 ]]; then
  command -v sudo >/dev/null || fail "Run as root or install sudo."
  SUDO=(sudo)
fi
mkdir -p "${OUT_DIR}"
rm -rf -- "${ROOTFS}"
mkdir -p "${ROOTFS}"

# This is a generic userspace foundation. libvulkan1 is a loader only:
# no Mesa, Turnip or Mali vendor driver is bundled.
PACKAGES=(
  ca-certificates libgcc-s1 libstdc++6 libunwind8 zlib1g libzstd1
  libx11-6 libxext6 libxrender1 libxfixes3 libxcursor1 libxi6
  libxrandr2 libxinerama1 libxcomposite1 libxdamage1 libxss1 libxxf86vm1
  libasound2 libpulse0 libvulkan1
  libfreetype6 libfontconfig1 fonts-dejavu-core
)
INCLUDE="$(IFS=,; printf '%s' "${PACKAGES[*]}")"
printf 'Building Debian %s ARM64 from %s\n' "${SUITE}" "${SNAPSHOT}"
"${SUDO[@]}" debootstrap --arch=arm64 --variant=minbase \
  --include="${INCLUDE}" --keyring="${KEYRING}" \
  "${SUITE}" "${ROOTFS}" "${MIRROR}"

# Native ARM64 execution validates the actual guest userspace, not just its ELF headers.
"${SUDO[@]}" chroot "${ROOTFS}" /usr/bin/env -i \
  PATH=/usr/sbin:/usr/bin:/sbin:/bin HOME=/root TMPDIR=/tmp \
  /bin/sh -ec '
    test "$(uname -m)" = aarch64
    test -x /bin/sh
    test -r /etc/os-release
    test -e /lib/ld-linux-aarch64.so.1
    test -n "$(getconf GNU_LIBC_VERSION)"
  '

"${SUDO[@]}" chmod 1777 "${ROOTFS}/tmp"
"${SUDO[@]}" rm -rf \
  "${ROOTFS}/usr/share/doc" "${ROOTFS}/usr/share/man" \
  "${ROOTFS}/usr/share/info" "${ROOTFS}/usr/share/lintian" \
  "${ROOTFS}/var/lib/apt/lists"
"${SUDO[@]}" mkdir -p \
  "${ROOTFS}/var/lib/apt/lists/partial" \
  "${ROOTFS}/var/cache/apt/archives/partial"

DASH="${ROOTFS}/usr/bin/dash"
LOADER="${ROOTFS}/lib/ld-linux-aarch64.so.1"
[[ -e "${DASH}" && -e "${LOADER}" ]] || fail "Guest shell or glibc loader is missing."
readelf -h "${DASH}" | grep -Eq 'Class:[[:space:]]+ELF64' || fail "Shell is not ELF64."
readelf -h "${DASH}" | grep -Eq 'Machine:[[:space:]]+AArch64' || fail "Shell is not AArch64."
readelf -l "${DASH}" | grep -Fq '/lib/ld-linux-aarch64.so.1' || fail "Unexpected guest ELF interpreter."
readelf -h "${LOADER}" | grep -Eq 'Machine:[[:space:]]+AArch64' || fail "glibc loader is not AArch64."
"${SUDO[@]}" chroot "${ROOTFS}" /lib/ld-linux-aarch64.so.1 --list /bin/sh

# PRoot binds Android /dev over this guest directory at launch. Remove only the
# known base-system character devices covered by that bind; reject unknown ones.
for node in null console full urandom ptmx random tty zero; do
  path="${ROOTFS}/dev/${node}"
  if [[ -c "${path}" ]]; then
    "${SUDO[@]}" rm -f -- "${path}"
  elif [[ -e "${path}" && ! -L "${path}" ]]; then
    fail "Unexpected non-symlink object in guest /dev: ${path}"
  fi
done

# Runtime Pack v2 cannot represent any remaining device nodes, FIFOs or sockets.
python3 - "${ROOTFS}" <<'PY'
import os, stat, sys
root = os.path.abspath(sys.argv[1])
bad = []
for current, directories, files in os.walk(root, topdown=True, followlinks=False):
    for name in directories + files:
        path = os.path.join(current, name)
        mode = os.lstat(path).st_mode
        if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode) or stat.S_ISLNK(mode)):
            bad.append(os.path.relpath(path, root))
if bad:
    print("Unsupported rootfs objects:", *bad, sep="\n  ", file=sys.stderr)
    raise SystemExit(1)
PY

"${SUDO[@]}" dpkg-query --admindir="${ROOTFS}/var/lib/dpkg" \
  --show --showformat='${binary:Package}\t${Version}\t${Architecture}\n' |
  LC_ALL=C sort > "${PACKAGE_LIST}"
if grep -Ev $'\t(arm64|all)$' "${PACKAGE_LIST}"; then fail "Unexpected package architecture in rootfs."; fi
if grep -E '^(mesa|mesa-vulkan|libvulkan-mesa|turnip)' "${PACKAGE_LIST}"; then
  fail "Unexpected graphics driver package in Mali-first base."
fi

SOURCE_DATE_EPOCH="$(date -u -d '2026-12-09T00:00:00Z' +%s)"
"${SUDO[@]}" tar --sort=name --format=posix --pax-option=delete=atime,delete=ctime \
  --numeric-owner --owner=0 --group=0 --mtime="@${SOURCE_DATE_EPOCH}" \
  -I 'zstd -19 -T1' -cf "${ARCHIVE}" -C "${OUT_DIR}" rootfs

LIBC_VERSION="$("${SUDO[@]}" dpkg-query --admindir="${ROOTFS}/var/lib/dpkg" \
  --show --showformat='${Version}' libc6:arm64)"
ARCHIVE_SHA256="$(sha256sum "${ARCHIVE}" | awk '{print $1}')"
PACKAGE_SHA256="$(sha256sum "${PACKAGE_LIST}" | awk '{print $1}')"
ARCHIVE_BYTES="$(stat -c '%s' "${ARCHIVE}")"
python3 - "${OUT_DIR}/rootfs-manifest.json" "${SUITE}" "${SNAPSHOT}" \
  "${LIBC_VERSION}" "${ARCHIVE}" "${ARCHIVE_SHA256}" "${ARCHIVE_BYTES}" \
  "${PACKAGE_LIST}" "${PACKAGE_SHA256}" <<'PY'
import json, os, sys
(out_path, suite, snapshot, libc_version, archive, archive_sha, archive_bytes,
 package_list, package_sha) = sys.argv[1:]
data = {
  "format": "nex-linux-glibc-rootfs", "format_version": 1,
  "distribution": "Debian", "suite": suite, "snapshot": snapshot,
  "architecture": "arm64", "libc": "glibc",
  "libc_package_version": libc_version,
  "dynamic_loader": "/lib/ld-linux-aarch64.so.1", "elf_machine": "AArch64",
  "root_directory": "rootfs", "archive": os.path.basename(archive),
  "archive_sha256": archive_sha, "archive_size_bytes": int(archive_bytes),
  "package_inventory": os.path.basename(package_list),
  "package_inventory_sha256": package_sha,
  "graphics": {
    "vulkan_loader_package": "libvulkan1",
    "mesa_driver_included": False, "turnip_included": False,
    "mali_vendor_driver_included": False
  },
  "scope": "glibc guest base only; Box64 and Wine are not included",
  "device_nodes": "standard guest /dev character nodes omitted; PRoot supplies Android /dev at launch"
}
with open(out_path, "w", encoding="utf-8", newline="\n") as stream:
    json.dump(data, stream, indent=2, sort_keys=True)
    stream.write("\n")
PY
printf '%s  %s\n' "${ARCHIVE_SHA256}" "$(basename "${ARCHIVE}")" > "${ARCHIVE}.sha256"
printf 'Verified Debian %s ARM64 rootfs; glibc %s\n' "${SUITE}" "${LIBC_VERSION}"
printf 'Archive: %s (%s bytes)\nSHA-256: %s\n' "${ARCHIVE}" "${ARCHIVE_BYTES}" "${ARCHIVE_SHA256}"
