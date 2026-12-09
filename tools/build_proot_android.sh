#!/usr/bin/env bash
set -eo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
WORK_DIR="$ROOT_DIR/build/proot-android-work"
OUT_DIR="$ROOT_DIR/build/proot-android-arm64"
if [ -n "$NEX_PROOT_WORK_DIR" ]; then WORK_DIR="$NEX_PROOT_WORK_DIR"; fi
if [ -n "$NEX_PROOT_OUT_DIR" ]; then OUT_DIR="$NEX_PROOT_OUT_DIR"; fi

PROOT_VERSION="5.1.107.104"
PROOT_ARCHIVE="proot-$PROOT_VERSION.zip"
PROOT_URL="https://github.com/termux/proot/archive/v$PROOT_VERSION.zip"
PROOT_SHA256="7d4886c519b743afcdb30a0b796038c7bf58ecd3447e9edb517062ba3ca15de8"

SHMEM_VERSION="0.7"
SHMEM_ARCHIVE="libandroid-shmem-$SHMEM_VERSION.tar.gz"
SHMEM_URL="https://github.com/termux/libandroid-shmem/archive/refs/tags/v$SHMEM_VERSION.tar.gz"
SHMEM_SHA256="1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867"

TALLOC_VERSION="2.5.0"
TALLOC_ARCHIVE="talloc-$TALLOC_VERSION.tar.gz"
TALLOC_URL="https://www.samba.org/ftp/talloc/$TALLOC_ARCHIVE"
TALLOC_SHA256="912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007"

ANDROID_API_LEVEL="26"
BUILD_JOBS="2"
ANDROID_APP_ID="com.suisuisui.nex"
if [ -n "$NEX_ANDROID_API_LEVEL" ]; then ANDROID_API_LEVEL="$NEX_ANDROID_API_LEVEL"; fi
if [ -n "$NEX_BUILD_JOBS" ]; then BUILD_JOBS="$NEX_BUILD_JOBS"; fi
if [ -n "$NEX_ANDROID_APP_ID" ]; then ANDROID_APP_ID="$NEX_ANDROID_APP_ID"; fi
if ! python3 -c 'import re,sys; sys.exit(0 if re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", sys.argv[1]) else 1)' "$ANDROID_APP_ID"; then
    echo "NEX_ANDROID_APP_ID is not a valid Android application id." >&2
    exit 2
fi
APP_PRIVATE_TMPDIR="/data/user/0/$ANDROID_APP_ID/cache/"

NDK_ROOT="$ANDROID_NDK_HOME"
if [ -z "$NDK_ROOT" ]; then NDK_ROOT="$ANDROID_NDK_ROOT"; fi
if [ -z "$NDK_ROOT" ] && [ -n "$ANDROID_SDK_ROOT" ]; then
    NDK_ROOT="$ANDROID_SDK_ROOT/ndk/26.3.11579264"
fi
if [ -z "$NDK_ROOT" ] && [ -n "$ANDROID_HOME" ]; then
    NDK_ROOT="$ANDROID_HOME/ndk/26.3.11579264"
fi
if [ -z "$NDK_ROOT" ] || [ ! -d "$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64" ]; then
    echo "Android NDK r26.3.11579264 is required. Set ANDROID_NDK_HOME or ANDROID_SDK_ROOT." >&2
    exit 2
fi

TOOLCHAIN="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
TARGET_TRIPLE="aarch64-linux-android"
CC="$TOOLCHAIN/$TARGET_TRIPLE$ANDROID_API_LEVEL-clang"
AR="$TOOLCHAIN/llvm-ar"
RANLIB="$TOOLCHAIN/llvm-ranlib"
STRIP="$TOOLCHAIN/llvm-strip"
OBJCOPY="$TOOLCHAIN/llvm-objcopy"
OBJDUMP="$TOOLCHAIN/llvm-objdump"
READELF="$TOOLCHAIN/llvm-readelf"

for tool in "$CC" "$AR" "$RANLIB" "$STRIP" "$OBJCOPY" "$OBJDUMP" "$READELF"; do
    if [ ! -x "$tool" ]; then
        echo "Missing Android NDK tool: $tool" >&2
        exit 2
    fi
done

rm -rf "$WORK_DIR" "$OUT_DIR"
mkdir -p "$WORK_DIR/downloads" "$WORK_DIR/src" "$WORK_DIR/prefix/lib" \
         "$WORK_DIR/prefix/include/sys" "$OUT_DIR/bin" "$OUT_DIR/licenses"

download_verified() {
    url="$1"
    destination="$2"
    expected="$3"
    curl --fail --location --retry 3 --retry-delay 2 --silent --show-error \
        "$url" --output "$destination"
    printf '%s  %s\n' "$expected" "$destination" | sha256sum --check
}

echo "[NEX] Downloading pinned Termux PRoot source $PROOT_VERSION"
download_verified "$PROOT_URL" "$WORK_DIR/downloads/$PROOT_ARCHIVE" "$PROOT_SHA256"
unzip -q "$WORK_DIR/downloads/$PROOT_ARCHIVE" -d "$WORK_DIR/src"
PROOT_SRC="$WORK_DIR/src/proot-$PROOT_VERSION"
python3 "$ROOT_DIR/tools/patch_proot_android.py" "$PROOT_SRC"

echo "[NEX] Downloading pinned Android shared-memory shim $SHMEM_VERSION"
download_verified "$SHMEM_URL" "$WORK_DIR/downloads/$SHMEM_ARCHIVE" "$SHMEM_SHA256"
tar -xzf "$WORK_DIR/downloads/$SHMEM_ARCHIVE" -C "$WORK_DIR/src"
SHMEM_SRC="$WORK_DIR/src/libandroid-shmem-$SHMEM_VERSION"

echo "[NEX] Downloading pinned talloc $TALLOC_VERSION"
download_verified "$TALLOC_URL" "$WORK_DIR/downloads/$TALLOC_ARCHIVE" "$TALLOC_SHA256"
tar -xzf "$WORK_DIR/downloads/$TALLOC_ARCHIVE" -C "$WORK_DIR/src"
TALLOC_SRC="$WORK_DIR/src/talloc-$TALLOC_VERSION"

PREFIX="$WORK_DIR/prefix"
export CC AR RANLIB STRIP
export CFLAGS="-O2 -fPIC -D_FILE_OFFSET_BITS=64"
export LDFLAGS=""

echo "[NEX] Cross-building static talloc for Android ARM64"
cat > "$TALLOC_SRC/cross-answers.txt" <<'ANSWERS'
Checking uname sysname type: "Linux"
Checking uname machine type: "dontcare"
Checking uname release type: "dontcare"
Checking uname version type: "dontcare"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: OK
Checking for large file support without additional flags: OK
Checking for working strptime: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: OK
Checking getconf large file support flags work: OK
ANSWERS

(
    cd "$TALLOC_SRC"
    ./configure --prefix="$PREFIX" \
        --disable-rpath \
        --disable-python \
        --cross-compile \
        --cross-answers=cross-answers.txt
    make -j"$BUILD_JOBS"
    make install
    cd bin/default
    # Bionic lacks memset_explicit. talloc's configure fallback references
    # rep_memset_explicit, so provide Samba's minimal LGPL-compatible fallback
    # as a separate object in the static archive.
    "$CC" -O2 -fPIC -D_GNU_SOURCE -c \
        "$ROOT_DIR/tools/talloc_bionic_compat.c" -o nex_bionic_replace.o
    "$AR" rcs libtalloc.a talloc*.o nex_bionic_replace.o
    "$RANLIB" libtalloc.a
    "$TOOLCHAIN/llvm-nm" --defined-only libtalloc.a | \
        awk '/ rep_memset_explicit$/{found=1} {print} END{exit !found}'
    install -D -m 0644 libtalloc.a "$PREFIX/lib/libtalloc.a"
)

echo "[NEX] Cross-building static libandroid-shmem for Android API $ANDROID_API_LEVEL"
# Bionic's NDK paths.h does not define _PATH_TMP. Use the NEX app's private
# cache directory; /data/local/tmp is not writable by an ordinary app UID.
export CFLAGS="-O2 -fPIC -D_FILE_OFFSET_BITS=64 -D_PATH_TMP=\\\"$APP_PRIVATE_TMPDIR\\\""
(
    cd "$SHMEM_SRC"
    make CC="$CC" AR="$AR" libandroid-shmem.a
    install -D -m 0644 libandroid-shmem.a "$PREFIX/lib/libandroid-shmem.a"
    install -D -m 0644 shm.h "$PREFIX/include/sys/shm.h"
)

# Force the PRoot link to consume the static dependency archives. The final
# executable then needs only Android platform libraries from /system/lib64.
rm -f "$PREFIX"/lib/libtalloc.so* "$PREFIX"/lib/libandroid-shmem.so*

echo "[NEX] Building Termux Android/Bionic PRoot"
unset PROOT_UNBUNDLE_LOADER || true
export CPPFLAGS="-D_PATH_TMP=\\\"$APP_PRIVATE_TMPDIR\\\" -D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 -DVERSION=\\\"$PROOT_VERSION-nex\\\" -I$PREFIX/include"
export CFLAGS="-O2 -Wall -Wextra -fPIC"
export LDFLAGS="-L$PREFIX/lib -Wl,--start-group -ltalloc -landroid-shmem -landroid -llog -Wl,--end-group"

(
    cd "$PROOT_SRC"
    make -C src clean
    make -C src WITHOUT_PYTHON=1 PROOT_WITH_LIBANDROID_SHMEM=true \
        CC="$CC" AR="$AR" STRIP="$STRIP" OBJCOPY="$OBJCOPY" OBJDUMP="$OBJDUMP" \
        -j"$BUILD_JOBS" proot
)

PROOT_BIN="$PROOT_SRC/src/proot"
if [ ! -s "$PROOT_BIN" ]; then
    echo "PRoot build did not produce src/proot" >&2
    exit 1
fi
install -m 0755 "$PROOT_BIN" "$OUT_DIR/bin/proot"

"$READELF" -h "$OUT_DIR/bin/proot" > "$OUT_DIR/elf-header.txt"
"$READELF" -l "$OUT_DIR/bin/proot" > "$OUT_DIR/elf-program-headers.txt"
"$READELF" -d "$OUT_DIR/bin/proot" > "$OUT_DIR/elf-dynamic.txt"

grep -q "Class:.*ELF64" "$OUT_DIR/elf-header.txt"
grep -q "Machine:.*AArch64" "$OUT_DIR/elf-header.txt"
grep -q "Requesting program interpreter: /system/bin/linker64" "$OUT_DIR/elf-program-headers.txt"
if grep -Eiq 'NEEDED.*(libtalloc|libandroid-shmem)' "$OUT_DIR/elf-dynamic.txt"; then
    echo "PRoot unexpectedly depends on a bundled build-time library." >&2
    cat "$OUT_DIR/elf-dynamic.txt" >&2
    exit 1
fi
# The build version and source hashes are recorded in metadata.json below.
# Do not require a version string in the ELF: upstream may not reference VERSION
# in a retained string table. ELF machine/interpreter/NEEDED checks are authoritative.

cp "$PROOT_SRC/COPYING" "$OUT_DIR/licenses/PROOT-GPL-2.0"
if [ -f "$TALLOC_SRC/COPYING" ]; then
    cp "$TALLOC_SRC/COPYING" "$OUT_DIR/licenses/TALLOC-GPL-3.0"
fi
if [ -f "$SHMEM_SRC/LICENSE" ]; then
    cp "$SHMEM_SRC/LICENSE" "$OUT_DIR/licenses/LIBANDROID-SHMEM-BSD-3-CLAUSE"
elif [ -f "$SHMEM_SRC/LICENSE.txt" ]; then
    cp "$SHMEM_SRC/LICENSE.txt" "$OUT_DIR/licenses/LIBANDROID-SHMEM-BSD-3-CLAUSE"
fi

cat > "$OUT_DIR/metadata.json" <<EOF
{
  "component": "proot",
  "component_version": "$PROOT_VERSION-nex",
  "host": "android",
  "abi": "arm64-v8a",
  "libc": "bionic",
  "min_api": $ANDROID_API_LEVEL,
  "source": {
    "repository": "https://github.com/termux/proot",
    "tag": "v$PROOT_VERSION",
    "archive_sha256": "$PROOT_SHA256"
  },
  "dependencies": {
    "libandroid-shmem": {
      "version": "$SHMEM_VERSION",
      "archive_sha256": "$SHMEM_SHA256",
      "linked": "static"
    },
    "talloc": {
      "version": "$TALLOC_VERSION",
      "archive_sha256": "$TALLOC_SHA256",
      "linked": "static"
    }
  },
  "runtime_dynamic_dependencies": "Android platform libraries only",
  "entrypoint": "bin/proot",
  "license": "GPL-2.0-or-later"
}
EOF

(
    cd "$OUT_DIR"
    sha256sum bin/proot metadata.json > SHA256SUMS
    zip -qr "$ROOT_DIR/build/nex-proot-android-arm64.zip" .
)

echo "[NEX] PRoot Android ARM64 build complete"
cat "$OUT_DIR/elf-header.txt"
cat "$OUT_DIR/elf-dynamic.txt"
sha256sum "$OUT_DIR/bin/proot" "$ROOT_DIR/build/nex-proot-android-arm64.zip"
