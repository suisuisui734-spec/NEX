#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
LOCK_FILE="${REPO_ROOT}/tools/wine-source.lock.json"
OUT_DIR="${NEX_WINE_BUILD_DIR:-${REPO_ROOT}/build/nex-wine-11-wow64-x86_64}"
SOURCE_DIR="${OUT_DIR}/source"
INSTALL_ROOT="${OUT_DIR}/install"
STAGE_ROOT="${OUT_DIR}/stage"
OVERLAY_ROOT="${STAGE_ROOT}/rootfs"
ARCHIVE="${OUT_DIR}/nex-wine-11-wow64-x86_64.tar.zst"
DEPS_LIST="${OUT_DIR}/elf-dependencies.txt"
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
case "${OUT_DIR}" in "${REPO_ROOT}"/build/*) ;; *) fail "Output must stay under repository build/";; esac
[[ "$(dpkg --print-architecture)" == amd64 ]] || fail "Wine guest must be built natively for amd64."
[[ "$(uname -m)" == x86_64 ]] || fail "Expected native x86_64 Wine build host."
[[ "$(getconf GNU_LIBC_VERSION | awk '{print $2}' | cut -d. -f1-2)" == 2.36 ]] || fail "Wine build must use Bookworm glibc 2.36."
for tool in curl tar sha256sum gcc make readelf lddtree file zstd python3; do command -v "${tool}" >/dev/null || fail "Missing tool: ${tool}"; done
command -v i686-w64-mingw32-gcc >/dev/null || fail "i686 MinGW compiler is required."
command -v x86_64-w64-mingw32-gcc >/dev/null || fail "x86_64 MinGW compiler is required."

read_lock() { python3 - "${LOCK_FILE}" "$1" <<'PY'
import json,sys
print(json.load(open(sys.argv[1],encoding="utf-8"))[sys.argv[2]])
PY
}
WINE_URL="$(read_lock url)"
WINE_SHA="$(read_lock sha256)"
WINE_VERSION="$(read_lock version)"
rm -rf -- "${SOURCE_DIR}" "${INSTALL_ROOT}" "${STAGE_ROOT}"
mkdir -p "${SOURCE_DIR}" "${INSTALL_ROOT}" "${OVERLAY_ROOT}/opt"
SOURCE_ARCHIVE="${OUT_DIR}/wine-${WINE_VERSION}.tar.xz"
curl --fail --location --retry 3 --retry-delay 2 --silent --show-error "${WINE_URL}" --output "${SOURCE_ARCHIVE}"
printf '%s  %s\n' "${WINE_SHA}" "${SOURCE_ARCHIVE}" | sha256sum --check
tar -xJf "${SOURCE_ARCHIVE}" --strip-components=1 -C "${SOURCE_DIR}"
# Wine release tarballs identify the release as "Wine 11.0" in VERSION.
grep -Eq "^(Wine version |Wine )?${WINE_VERSION}$" "${SOURCE_DIR}/VERSION" ||
  fail "Wine source version mismatch: $(cat "${SOURCE_DIR}/VERSION") (expected ${WINE_VERSION})."
python3 "${REPO_ROOT}/tools/patch_wine_virtual_desktop.py" "${SOURCE_DIR}"

cd "${SOURCE_DIR}"
./configure --prefix=/opt/wine --enable-archs=i386,x86_64
make -j"${NEX_BUILD_JOBS:-2}"
make install DESTDIR="${INSTALL_ROOT}"

WINE_BIN="${INSTALL_ROOT}/opt/wine/bin/wine"
[[ -f "${WINE_BIN}" && ! -L "${WINE_BIN}" ]] || fail "Wine WoW64 loader must be a regular ELF file."
readelf -h "${WINE_BIN}" > "${OUT_DIR}/wine-elf-header.txt"
readelf -l "${WINE_BIN}" > "${OUT_DIR}/wine-elf-program-headers.txt"
readelf --version-info "${WINE_BIN}" > "${OUT_DIR}/wine-elf-version-info.txt"
grep -Eq 'Class:[[:space:]]+ELF64' "${OUT_DIR}/wine-elf-header.txt" || fail "Wine is not ELF64."
grep -Eq 'Machine:[[:space:]]+Advanced Micro Devices X86-64' "${OUT_DIR}/wine-elf-header.txt" || fail "Wine is not x86_64."
grep -Fq '/lib64/ld-linux-x86-64.so.2' "${OUT_DIR}/wine-elf-program-headers.txt" || fail "Wrong Wine guest interpreter."

I386_NTDLL="$(find "${INSTALL_ROOT}/opt/wine" -type f -path '*/i386-windows/ntdll.dll' -print -quit)"
X64_NTDLL="$(find "${INSTALL_ROOT}/opt/wine" -type f -path '*/x86_64-windows/ntdll.dll' -print -quit)"
[[ -n "${I386_NTDLL}" && -n "${X64_NTDLL}" ]] || fail "Wine WoW64 lacks i386 or x86_64 PE ntdll.dll."

# Wineboot's start.exe needs these built-in PE modules in the matching architecture
# directory. Checking ntdll.dll alone is insufficient: a partial PE install can
# produce runtime errors such as shell32.dll/ucrtbase.dll/user32.dll not found.
for arch in i386 x86_64; do
  arch_dir="${INSTALL_ROOT}/opt/wine/lib/wine/${arch}-windows"
  [[ -d "${arch_dir}" ]] || fail "Wine ${arch} PE module directory is missing: ${arch_dir}"
  for module in ntdll.dll kernel32.dll user32.dll shell32.dll ucrtbase.dll start.exe; do
    [[ -s "${arch_dir}/${module}" ]] ||
      fail "Wine ${arch} PE runtime is incomplete: missing ${arch_dir}/${module}"
  done
done

python3 - "${INSTALL_ROOT}/opt/wine/lib/wine" <<'PY'
import pathlib, struct, sys

root = pathlib.Path(sys.argv[1])
expected = {"i386": 0x014c, "x86_64": 0x8664}
modules = ("ntdll.dll", "kernel32.dll", "user32.dll",
           "shell32.dll", "ucrtbase.dll", "start.exe")

for arch, machine in expected.items():
    directory = root / f"{arch}-windows"
    for name in modules:
        path = directory / name
        with path.open("rb") as stream:
            header = stream.read(64)
            if len(header) < 64 or header[:2] != b"MZ":
                raise SystemExit(f"Invalid PE DOS header: {path}")
            pe_offset = struct.unpack_from("<I", header, 0x3c)[0]
            stream.seek(pe_offset)
            signature = stream.read(6)
        if len(signature) != 6 or signature[:4] != bytes((80, 69, 0, 0)):
            raise SystemExit(f"Invalid PE signature: {path}")
        actual = struct.unpack_from("<H", signature, 4)[0]
        if actual != machine:
            raise SystemExit(
                f"Wrong PE machine for {path}: 0x{actual:04x}, expected 0x{machine:04x}"
            )
        print(f"Verified {arch} PE: {name}")
PY

# The Wine prefix is fixed to /opt/wine; point it to the staged install for smoke tests.
rm -rf /opt/wine
ln -s "${INSTALL_ROOT}/opt/wine" /opt/wine
LD_LIBRARY_PATH="/opt/wine/lib:/opt/wine/lib/wine/x86_64-unix" /opt/wine/bin/wine --version \
  > "${OUT_DIR}/wine-version.txt" 2>&1
grep -q "wine-${WINE_VERSION}" "${OUT_DIR}/wine-version.txt" || fail "Wine --version smoke test failed."

: > "${DEPS_LIST}"
is_elf_file() {
  local magic
  magic="$(od -An -N4 -tx1 "$1" | tr -d '[:space:]')"
  [[ "$magic" == "7f454c46" ]]
}
while IFS= read -r -d '' candidate; do
  # Wine installs static archives beside ELF objects; only scan real ELF files.
  if is_elf_file "${candidate}"; then
    LD_LIBRARY_PATH="/opt/wine/lib:/opt/wine/lib/wine/x86_64-unix" lddtree -l "${candidate}" >> "${DEPS_LIST}"
  fi
done < <(find "${INSTALL_ROOT}/opt/wine" -type f -print0)
sort -u "${DEPS_LIST}" -o "${DEPS_LIST}"
python3 "${REPO_ROOT}/tools/copy_elf_dependencies.py" \
  "${INSTALL_ROOT}" "${OVERLAY_ROOT}" "${DEPS_LIST}"
cp -a "${INSTALL_ROOT}/opt/wine" "${OVERLAY_ROOT}/opt/wine"
if [[ -f "${SOURCE_DIR}/LICENSE" ]]; then
  cp "${SOURCE_DIR}/LICENSE" "${OUT_DIR}/WINE-LICENSE.txt"
elif [[ -f "${SOURCE_DIR}/COPYING.LIB" ]]; then
  cp "${SOURCE_DIR}/COPYING.LIB" "${OUT_DIR}/WINE-LICENSE.txt"
fi

STAGED_WINE="${OVERLAY_ROOT}/opt/wine/bin/wine"
[[ -f "${STAGED_WINE}" && -x "${STAGED_WINE}" ]] || fail "Staged Wine loader missing."
readelf -h "${STAGED_WINE}" | grep -Eq 'Machine:[[:space:]]+Advanced Micro Devices X86-64' || fail "Wrong staged Wine ELF machine."

python3 - "${OVERLAY_ROOT}" <<'PY'
import os,stat,sys
root=os.path.abspath(sys.argv[1]); bad=[]
for current,dirs,files in os.walk(root,topdown=True,followlinks=False):
    for name in dirs+files:
        path=os.path.join(current,name); mode=os.lstat(path).st_mode
        if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode) or stat.S_ISLNK(mode)):
            bad.append(os.path.relpath(path,root))
if bad:
    print("Unsupported Wine overlay objects:",*bad,sep="\n  ",file=sys.stderr); raise SystemExit(1)
PY

MAX_GLIBC="$(python3 - "${OUT_DIR}/wine-elf-version-info.txt" <<'PY'
import re,sys
text=open(sys.argv[1],encoding="utf-8").read()
values=[tuple(map(int,x.split("."))) for x in re.findall(r"GLIBC_(\d+(?:\.\d+)+)",text)]
if not values: raise SystemExit("No GLIBC symbol versions found.")
print(".".join(map(str,max(values))))
PY
)"
python3 - "${MAX_GLIBC}" <<'PY'
import sys
parts=tuple(map(int,sys.argv[1].split(".")))
if parts>(2,36): raise SystemExit("Wine requires newer than Bookworm glibc 2.36.")
PY

WINE_BIN_SHA="$(sha256sum "${STAGED_WINE}" | awk '{print $1}')"
SOURCE_SHA="$(sha256sum "${SOURCE_ARCHIVE}" | awk '{print $1}')"
SOURCE_DATE_EPOCH="$(date -u -d '2026-12-09T00:00:00Z' +%s)"
python3 - "${OUT_DIR}/wine-component.json" "${WINE_VERSION}" "${WINE_SHA}" \
  "${SOURCE_SHA}" "${WINE_BIN_SHA}" "${MAX_GLIBC}" <<'PY'
import json,sys
(out,version,locked_sha,actual_sha,binary_sha,max_glibc)=sys.argv[1:]
data={
 "format":"nex-runtime-component","format_version":1,"component":"wine",
 "version":version+"-wow64",
 "source":{"repository":"https://dl.winehq.org/wine/source/11.0/wine-11.0.tar.xz",
           "version":version,"locked_sha256":locked_sha,"actual_sha256":actual_sha},
 "target":{"os":"linux","architecture":"x86_64","libc":"glibc",
           "glibc_baseline":"2.36","maximum_required_glibc_symbol":max_glibc,
           "pe_architectures":["i386","x86_64"]},
 "build":{"configure":"--enable-archs=i386,x86_64","prefix":"/opt/wine",
          "build_environment":"Debian 12 Bookworm amd64","no_32bit_unix_runtime":True},
 "entrypoint":"rootfs/opt/wine/bin/wine","sha256":{"wine_loader":binary_sha},
 "patches":["win32u: guard a null virtual-desktop parent before setting SWP_NOREDRAW"],
 "validation":["Wine --version succeeds","ELF64/x86_64","Bookworm x86_64 glibc interpreter",
               "i386 and x86_64 PE ntdll modules exist",
               "i386 and x86_64 start.exe plus shell32/user32/ucrtbase/kernel32 core PE modules exist and match architecture",
               "recursive ELF dependencies staged",
               "glibc symbol requirements fit Bookworm 2.36"],
 "core_builtin_pe_modules":["ntdll.dll","kernel32.dll","user32.dll","shell32.dll","ucrtbase.dll","start.exe"],
 "validated_pe_architectures":["i386","x86_64"],
 "scope":"Wine guest overlay; graphics bridge and Android game execution remain unvalidated"
}
with open(out,"w",encoding="utf-8",newline="\n") as f:
 json.dump(data,f,indent=2,sort_keys=True); f.write("\n")
PY

tar --sort=name --format=posix --pax-option=delete=atime,delete=ctime \
  --numeric-owner --owner=0 --group=0 --mtime="@${SOURCE_DATE_EPOCH}" \
  -I 'zstd -15 -T1' -cf "${ARCHIVE}" -C "${STAGE_ROOT}" rootfs
(cd "${OUT_DIR}" && sha256sum "$(basename "${ARCHIVE}")" > "$(basename "${ARCHIVE}").sha256")
sha256sum "${STAGED_WINE}" "${ARCHIVE}" > "${OUT_DIR}/SHA256SUMS"

printf 'Wine %s WoW64 build verified.\n' "${WINE_VERSION}"
cat "${OUT_DIR}/wine-version.txt"
printf 'Maximum required GLIBC: %s\n' "${MAX_GLIBC}"
printf 'i386 PE ntdll: %s\n' "${I386_NTDLL}"
printf 'x86_64 PE ntdll: %s\n' "${X64_NTDLL}"
[[ -s "${ARCHIVE}" ]] || fail "Wine overlay archive is missing or empty."
(
  cd "${OUT_DIR}"
  sha256sum --check "$(basename "${ARCHIVE}").sha256"
)
ARCHIVE_SIZE_BYTES="$(stat -c '%s' "${ARCHIVE}")"
ARCHIVE_SHA256="$(sha256sum "${ARCHIVE}" | awk '{print $1}')"
printf 'Overlay archive: %s\n' "${ARCHIVE}"
printf 'Overlay size bytes: %s\n' "${ARCHIVE_SIZE_BYTES}"
printf 'Overlay SHA-256: %s\n' "${ARCHIVE_SHA256}"
