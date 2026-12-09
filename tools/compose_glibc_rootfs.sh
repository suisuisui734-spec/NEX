#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
BASE_DIR="${NEX_ROOTFS_BASE_DIR:-${REPO_ROOT}/build/nex-debian-bookworm-glibc-arm64}"
BOX64_DIR="${NEX_BOX64_ARTIFACT_DIR:-${REPO_ROOT}/build/box64-artifact}"
OUT_DIR="${NEX_COMPOSED_ROOTFS_DIR:-${REPO_ROOT}/build/nex-rootfs-box64-arm64}"
MERGE_DIR="${OUT_DIR}/merged"
ROOTFS="${MERGE_DIR}/rootfs"
BOX64_ARCHIVE="${BOX64_DIR}/nex-box64-linux-arm64.tar.zst"
BOX64_CHECKSUM="${BOX64_DIR}/nex-box64-linux-arm64.tar.zst.sha256"
BOX64_MANIFEST="${BOX64_DIR}/box64-component.json"
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

case "${OUT_DIR}" in "${REPO_ROOT}"/build/*) ;; *) fail "Output must stay under repository build/";; esac
[[ -d "${BASE_DIR}/rootfs" ]] || fail "Base Debian rootfs is missing."
[[ -s "${BOX64_ARCHIVE}" && -s "${BOX64_CHECKSUM}" ]] || fail "Box64 archive or checksum is missing."
# The Box64 build embeds its manifest inside the overlay archive.
if [[ ! -s "${BOX64_MANIFEST}" ]]; then
  tar --zstd -xOf "${BOX64_ARCHIVE}" box64-component.json > "${BOX64_MANIFEST}" ||
    fail "Box64 component manifest is missing from the overlay archive."
fi
[[ -s "${BOX64_MANIFEST}" ]] || fail "Box64 component manifest is empty."
for tool in zstd readelf chroot; do command -v "${tool}" >/dev/null || fail "Missing tool: ${tool}"; done

expected="$(awk 'NR==1 {print $1}' "${BOX64_CHECKSUM}")"
actual="$(sha256sum "${BOX64_ARCHIVE}" | awk '{print $1}')"
[[ "${expected}" == "${actual}" ]] || fail "Box64 artifact checksum mismatch."
box64_version="$(python3 - "${BOX64_MANIFEST}" <<'PY'
import json,sys
print(json.load(open(sys.argv[1],encoding="utf-8"))["version"])
PY
)"
box64_commit="$(python3 - "${BOX64_MANIFEST}" <<'PY'
import json,sys
print(json.load(open(sys.argv[1],encoding="utf-8"))["source"]["commit"])
PY
)"
[[ "${box64_version}" == *"v0.4.5"* ]] || fail "Unexpected Box64 version: ${box64_version}"
[[ "${box64_commit}" == "3c3aa710ae1513dfb5fe51ab00b572cf26c10834" ]] || fail "Box64 source revision mismatch."

rm -rf -- "${MERGE_DIR}"
mkdir -p "${MERGE_DIR}"
cp -a "${BASE_DIR}/rootfs" "${ROOTFS}"
tar --zstd -xf "${BOX64_ARCHIVE}" -C "${MERGE_DIR}"
BOX64_BIN="${ROOTFS}/usr/local/bin/box64"
[[ -f "${BOX64_BIN}" && -x "${BOX64_BIN}" ]] || fail "Box64 was not merged."
readelf -h "${BOX64_BIN}" | grep -Eq 'Class:[[:space:]]+ELF64' || fail "Box64 is not ELF64."
readelf -h "${BOX64_BIN}" | grep -Eq 'Machine:[[:space:]]+AArch64' || fail "Box64 is not AArch64."
readelf -l "${BOX64_BIN}" | grep -Fq '/lib/ld-linux-aarch64.so.1' || fail "Box64 has the wrong guest interpreter."

# This executes the ARM64 binary in the exact composed Bookworm rootfs.
chroot "${ROOTFS}" /lib/ld-linux-aarch64.so.1 --list /usr/local/bin/box64
chroot "${ROOTFS}" /usr/local/bin/box64 --version > "${OUT_DIR}/box64-version-in-rootfs.txt" 2>&1
chroot "${ROOTFS}" /usr/local/bin/box64 --help > "${OUT_DIR}/box64-help-in-rootfs.txt" 2>&1
grep -q 'Box64 arm64 v0.4.5' "${OUT_DIR}/box64-version-in-rootfs.txt" || fail "Box64 chroot smoke test failed."

python3 - "${ROOTFS}" <<'PY'
import os,stat,sys
root=os.path.abspath(sys.argv[1]); bad=[]
for current,dirs,files in os.walk(root,topdown=True,followlinks=False):
    for name in dirs+files:
        p=os.path.join(current,name); mode=os.lstat(p).st_mode
        if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode) or stat.S_ISLNK(mode)):
            bad.append(os.path.relpath(p,root))
if bad:
    print("Unsupported rootfs objects:",*bad,sep="\n  ",file=sys.stderr); raise SystemExit(1)
PY

base_sha="$(sha256sum "${BASE_DIR}/nex-debian-bookworm-glibc-arm64.tar.zst" | awk '{print $1}')"
box64_bin_sha="$(sha256sum "${BOX64_BIN}" | awk '{print $1}')"
rootfs_version="bookworm-20261209-box64-0.4.5"
archive="${OUT_DIR}/nex-rootfs-bookworm-box64-arm64.tar.zst"
source_date_epoch="$(date -u -d '2026-12-09T00:00:00Z' +%s)"
tar --sort=name --format=posix --pax-option=delete=atime,delete=ctime \
  --numeric-owner --owner=0 --group=0 --mtime="@${source_date_epoch}" \
  -I 'zstd -19 -T1' -cf "${archive}" -C "${MERGE_DIR}" rootfs
archive_sha="$(sha256sum "${archive}" | awk '{print $1}')"
archive_bytes="$(stat -c '%s' "${archive}")"

python3 - "${OUT_DIR}/rootfs-box64-manifest.json" "${rootfs_version}" \
  "${base_sha}" "${actual}" "${box64_version}" "${box64_commit}" \
  "${box64_bin_sha}" "${archive_sha}" "${archive_bytes}" <<'PY'
import json,sys
(out,version,base_sha,overlay_sha,box64_version,box64_commit,box64_bin_sha,archive_sha,archive_bytes)=sys.argv[1:]
data={
 "format":"nex-rootfs-box64","format_version":1,"version":version,
 "distribution":"Debian Bookworm","snapshot":"20261209T000000Z",
 "architecture":"arm64","libc":"glibc","glibc_baseline":"2.36",
 "dynamic_loader":"/lib/ld-linux-aarch64.so.1",
 "box64":{"version":box64_version,"source_commit":box64_commit,
          "overlay_archive_sha256":overlay_sha,"binary_sha256":box64_bin_sha,
          "entrypoint":"rootfs/usr/local/bin/box64"},
 "base_rootfs_archive_sha256":base_sha,
 "composed_archive":"nex-rootfs-bookworm-box64-arm64.tar.zst",
 "composed_archive_sha256":archive_sha,"composed_archive_size_bytes":int(archive_bytes),
 "smoke_tests":["glibc loader resolves Box64 in chroot",
               "Box64 --version executes in composed rootfs",
               "Box64 --help executes in composed rootfs",
               "ELF64/AArch64/PT_INTERP verified"],
 "graphics":{"mali_driver_included":False,"turnip_included":False,
             "generic_vulkan_loader_only":True},
 "scope":"AArch64 glibc rootfs plus Box64; Wine is a separate component"
}
with open(out,"w",encoding="utf-8",newline="\n") as f:
 json.dump(data,f,indent=2,sort_keys=True); f.write("\n")
PY
(cd "${OUT_DIR}" && sha256sum "$(basename "${archive}")" > "$(basename "${archive}").sha256")
printf 'Composed Debian rootfs + Box64 verified.\n'
cat "${OUT_DIR}/box64-version-in-rootfs.txt"
printf 'Archive: %s (%s bytes)\nSHA-256: %s\n' "${archive}" "${archive_bytes}" "${archive_sha}"
