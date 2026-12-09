#!/usr/bin/env python3
"""Apply the minimal, guarded NEX compatibility patch to pinned Termux PRoot."""
from __future__ import annotations

import sys
from pathlib import Path

MARKER = b"#include <stdlib.h>\n#include <signal.h>\n"
REPLACEMENT = (
    b"#include <stdlib.h>\n"
    b"#include <string.h>\n"
    b"#include <signal.h>\n"
)


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: patch_proot_android.py <proot-source-root>", file=sys.stderr)
        return 2

    source_root = Path(sys.argv[1]).resolve()
    target = source_root / "src/extension/ashmem_memfd/ashmem_memfd.c"
    if not target.is_file():
        print(f"PRoot Android ashmem source not found: {target}", file=sys.stderr)
        return 2

    source = target.read_bytes()
    matches = source.count(MARKER)
    if matches != 1:
        print(
            "Refusing to patch unexpected ashmem_memfd.c: "
            f"expected one include marker, found {matches}.",
            file=sys.stderr,
        )
        return 2

    patched = source.replace(MARKER, REPLACEMENT, 1)
    if patched == source or patched.count(b"#include <string.h>") != 1:
        print("PRoot Android string.h patch validation failed.", file=sys.stderr)
        return 2

    target.write_bytes(patched)
    print("Applied guarded Android ashmem_memfd string.h patch.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
