#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
LOCK_FILE="${REPO_ROOT}/tools/box64-source.lock.json"
OUT_DIR="${NEX_BOX64_BUILD_DIR:-${REPO_ROOT}/build/nex-box64-linux-arm64}"
SOURCE_DIR="${OUT_DIR}/source"
BUILD_DIR="${OUT_DIR}/build"
STAGE_DIR="${OUT_DIR}/stage"
ARCHIVE="${OUT_DIR}/nex-box64-linux-arm64.tar.zst"

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

case "${OUT_DIR}" in
  "${REPO_ROOT}"/build/*) ;;
  *) fail "Build output must stay inside repository build/";;
esac

[[ "$(dpkg --print-architecture)" == "arm64" ]] ||
  fail "Box64 must be built on native Debian ARM64 for this milestone."
[[ "$(uname -m)" == "aarch64" ]] ||
  fail "Expected native AArch64 execution; cross/emulated build is not accepted."
[[ "$(getconf GNU_LIBC_VERSION | awk '{print $2}' | cut -d. -f1-2)" == "2.36" ]] ||
  fail "Build container must use Debian Bookworm glibc 2.36."
for tool in cmake gcc g++ make git python3 curl readelf ldd zstd; do
  command -v "${tool}" >/dev/null || fail "Missing build tool: ${tool}"
done

BOX64_COMMIT="$(python3 - "${LOCK_FILE}" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as stream:
    print(json.load(stream)["commit"])
PY
)"
BOX64_REPOSITORY="$(python3 - "${LOCK_FILE}" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as stream:
    print(json.load(stream)["repository"])
PY
)"
[[ "${BOX64_COMMIT}" =~ ^[0-9a-f]{40}$ ]] || fail "Invalid pinned Box64 commit."
mkdir -p "${OUT_DIR}"
rm -rf -- "${SOURCE_DIR}" "${BUILD_DIR}" "${STAGE_DIR}"
mkdir -p "${SOURCE_DIR}"

printf 'NEX Box64 build\n'
printf 'Repository: %s\nCommit: %s\n' "${BOX64_REPOSITORY}" "${BOX64_COMMIT}"
printf 'Host ABI: AArch64 Linux / %s\n' "$(getconf GNU_LIBC_VERSION | awk '{print $2}')"

git -C "${SOURCE_DIR}" init -q
git -C "${SOURCE_DIR}" remote add origin "${BOX64_REPOSITORY}"
git -C "${SOURCE_DIR}" fetch --depth=1 origin "${BOX64_COMMIT}"
git -C "${SOURCE_DIR}" checkout --detach FETCH_HEAD
ACTUAL_COMMIT="$(git -C "${SOURCE_DIR}" rev-parse HEAD)"
[[ "${ACTUAL_COMMIT}" == "${BOX64_COMMIT}" ]] || fail "Checked out Box64 commit does not match lock."
SOURCE_TREE_SHA256="$(git -C "${SOURCE_DIR}" archive --format=tar HEAD | sha256sum | awk '{print $1}')"

# CI=ON avoids regenerating upstream wrapper lists. Use the checked-in generated
# files from the pinned source commit and fail if any are absent.
for required in \
  src/wrapped/generated/functions_list.txt \
  src/wrapped/generated/wrapper.c \
  src/wrapped32/generated/functions_list.txt; do
  [[ -s "${SOURCE_DIR}/${required}" ]] || fail "Pinned upstream source is missing ${required}"
done

cmake -S "${SOURCE_DIR}" -B "${BUILD_DIR}" \
  -DARM64=ON \
  -DARM_DYNAREC=ON \
  -DBAD_SIGNAL=ON \
  -DBOX32=OFF \
  -DBOX32_BINFMT=OFF \
  -DCI=ON \
  -DCMAKE_BUILD_TYPE=RelWithDebInfo

grep -qx 'ARM64:BOOL=ON' "${BUILD_DIR}/CMakeCache.txt" ||
  fail "CMake did not enable the generic ARM64 target."
grep -qx 'ARM_DYNAREC:BOOL=ON' "${BUILD_DIR}/CMakeCache.txt" ||
  fail "CMake did not enable ARM DynaRec."
grep -qx 'BAD_SIGNAL:BOOL=ON' "${BUILD_DIR}/CMakeCache.txt" ||
  fail "CMake did not enable the PRoot/Android-kernel signal workaround."
grep -qx 'BOX32:BOOL=OFF' "${BUILD_DIR}/CMakeCache.txt" ||
  fail "Box32 must remain disabled in this 64-bit-only milestone."

JOBS="${NEX_BUILD_JOBS:-2}"
cmake --build "${BUILD_DIR}" --parallel "${JOBS}"

BOX64_BIN="${BUILD_DIR}/box64"
[[ -x "${BOX64_BIN}" ]] || fail "Box64 executable was not produced."
"${BOX64_BIN}" --version > "${OUT_DIR}/box64-version.txt" 2>&1
"${BOX64_BIN}" --help > "${OUT_DIR}/box64-help.txt" 2>&1
ldd "${BOX64_BIN}" > "${OUT_DIR}/box64-ldd.txt" 2>&1
readelf -h "${BOX64_BIN}" > "${OUT_DIR}/box64-elf-header.txt"
readelf -l "${BOX64_BIN}" > "${OUT_DIR}/box64-elf-program-headers.txt"
readelf -d "${BOX64_BIN}" > "${OUT_DIR}/box64-elf-dynamic.txt"
readelf --version-info "${BOX64_BIN}" > "${OUT_DIR}/box64-elf-version-info.txt"

grep -Eq 'Class:[[:space:]]+ELF64' "${OUT_DIR}/box64-elf-header.txt" ||
  fail "Box64 output is not ELF64."
grep -Eq 'Machine:[[:space:]]+AArch64' "${OUT_DIR}/box64-elf-header.txt" ||
  fail "Box64 output is not AArch64."
grep -Fq '/lib/ld-linux-aarch64.so.1' "${OUT_DIR}/box64-elf-program-headers.txt" ||
  fail "Box64 output does not use the Bookworm AArch64 glibc loader."
if grep -Fq 'not found' "${OUT_DIR}/box64-ldd.txt"; then
  cat "${OUT_DIR}/box64-ldd.txt" >&2
  fail "Box64 has unresolved shared-library dependencies."
fi

# Reject an accidental link against a newer Ubuntu runner glibc.
python3 - "${OUT_DIR}/box64-elf-version-info.txt" "$(getconf GNU_LIBC_VERSION | awk '{print $2}')" <<'PY'
import re
import sys

version_info, host_glibc = sys.argv[1:]
text = open(version_info, encoding="utf-8").read()
required = [tuple(map(int, value.split(".")))
            for value in re.findall(r"GLIBC_(\d+(?:\.\d+)+)", text)]
baseline = tuple(map(int, host_glibc.split(".")))
if not required:
    raise SystemExit("No GLIBC symbol versions found in Box64 output.")
maximum = max(required)
if maximum > baseline:
    raise SystemExit(
        "Box64 requires GLIBC_%s but build/rootfs baseline is GLIBC_%s"
        % (".".join(map(str, maximum)), host_glibc)
    )
print("Maximum required GLIBC symbol version: %s" % ".".join(map(str, maximum)))
print("Available Bookworm glibc baseline: %s" % host_glibc)
PY

VERSION_TEXT="$(tr '\n' ' ' < "${OUT_DIR}/box64-version.txt")"
GLIBC_VERSION="$(getconf GNU_LIBC_VERSION | awk '{print $2}')"
BIN_SHA256="$(sha256sum "${BOX64_BIN}" | awk '{print $1}')"

mkdir -p \
  "${STAGE_DIR}/rootfs/usr/local/bin" \
  "${STAGE_DIR}/rootfs/etc" \
  "${STAGE_DIR}/rootfs/usr/lib"
install -m 0755 "${BOX64_BIN}" "${STAGE_DIR}/rootfs/usr/local/bin/box64"
install -m 0644 "${SOURCE_DIR}/system/box64.box64rc" \
  "${STAGE_DIR}/rootfs/etc/box64.box64rc"
python3 "${REPO_ROOT}/tools/patch_box64_mobile_profile.py" \
  "${STAGE_DIR}/rootfs/etc/box64.box64rc" --max-cpu 8
CONFIG_SHA256="$(sha256sum "${STAGE_DIR}/rootfs/etc/box64.box64rc" | awk '{print $1}')"
if [[ -d "${SOURCE_DIR}/x64lib" ]]; then
  cp -a "${SOURCE_DIR}/x64lib" \
    "${STAGE_DIR}/rootfs/usr/lib/box64-x86_64-linux-gnu"
else
  fail "Pinned upstream x64lib directory is missing."
fi

# NEX launches Box64 explicitly and does not register binfmt_misc.
python3 - "${STAGE_DIR}/box64-component.json" \
  "${BOX64_COMMIT}" "${SOURCE_TREE_SHA256}" "${VERSION_TEXT}" \
  "${GLIBC_VERSION}" "${BIN_SHA256}" "${CONFIG_SHA256}" \
  "${OUT_DIR}/box64-elf-version-info.txt" <<'PY'
import json
import re
import sys

(out_path, commit, source_sha, version_text, glibc_version,
 binary_sha, config_sha, version_info_path) = sys.argv[1:]
text = open(version_info_path, encoding="utf-8").read()
required = [tuple(map(int, value.split(".")))
            for value in re.findall(r"GLIBC_(\d+(?:\.\d+)+)", text)]
maximum = max(required)
manifest = {
    "format": "nex-runtime-component",
    "format_version": 1,
    "component": "box64",
    "version": version_text.strip(),
    "source": {
        "repository": "https://github.com/ptitSeb/box64",
        "commit": commit,
        "git_archive_sha256": source_sha
    },
    "target": {
        "os": "linux",
        "architecture": "aarch64",
        "libc": "glibc",
        "minimum_glibc_abi": "2.36",
        "build_glibc": glibc_version,
        "maximum_required_glibc_symbol": ".".join(map(str, maximum))
    },
    "build": {
        "profile": "generic-arm64-linux-proot",
        "dynarec": "ARM_DYNAREC",
        "signal_workaround": "BAD_SIGNAL",
        "box32": False,
        "build_type": "RelWithDebInfo",
        "explicit_box64_launch": True,
        "binfmt_misc_registration": False,
        "mobile_cpu_profile": "BOX64_MAXCPU=8 for [wine] and [wine64]"
    },
    "install_overlay": {
        "binary": "rootfs/usr/local/bin/box64",
        "configuration": "rootfs/etc/box64.box64rc",
        "x86_64_guest_libraries": "rootfs/usr/lib/box64-x86_64-linux-gnu"
    },
    "sha256": {
        "box64": binary_sha,
        "box64_box64rc": config_sha
    },
    "validation": [
        "ELF64",
        "AArch64",
        "PT_INTERP /lib/ld-linux-aarch64.so.1",
        "ldd has no unresolved dependencies",
        "box64 --version exits successfully",
        "box64 --help exits successfully",
        "required GLIBC symbol versions fit the Bookworm ABI baseline"
    ],
    "scope": "Box64 component overlay only; Wine and a complete .nexpak are not included"
}
with open(out_path, "w", encoding="utf-8", newline="\n") as stream:
    json.dump(manifest, stream, indent=2, sort_keys=True)
    stream.write("\n")
PY

SOURCE_DATE_EPOCH="$(date -u -d '2026-12-09T13:06:35Z' +%s)"
tar --sort=name --format=posix --pax-option=delete=atime,delete=ctime \
  --numeric-owner --owner=0 --group=0 --mtime="@${SOURCE_DATE_EPOCH}" \
  -I 'zstd -19 -T1' \
  -cf "${ARCHIVE}" -C "${STAGE_DIR}" rootfs box64-component.json
sha256sum "${ARCHIVE}" > "${ARCHIVE}.sha256"
sha256sum \
  "${BOX64_BIN}" \
  "${STAGE_DIR}/rootfs/etc/box64.box64rc" \
  "${ARCHIVE}" > "${OUT_DIR}/SHA256SUMS"

printf '\nBox64 Linux/glibc build verified.\n'
cat "${OUT_DIR}/box64-version.txt"
printf 'GLIBC baseline: %s\n' "${GLIBC_VERSION}"
printf 'Box64 SHA-256: %s\n' "${BIN_SHA256}"
printf 'Overlay archive: %s (%s bytes)\n' \
  "${ARCHIVE}" "$(stat -c '%s' "${ARCHIVE}")"
printf 'Overlay SHA-256: %s\n' "$(sha256sum "${ARCHIVE}" | awk '{print $1}')"
