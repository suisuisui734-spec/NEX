#!/usr/bin/env python3
"""Apply the Wine 11 virtual-desktop redraw guard, with strict source checks."""
from __future__ import annotations

import argparse
from pathlib import Path

OLD = "if (!is_window_visible( parent )) winpos->flags |= SWP_NOREDRAW;"
NEW = "if (parent && !is_window_visible( parent )) winpos->flags |= SWP_NOREDRAW;"


def patch(source_root: Path) -> bool:
    source_root = source_root.resolve(strict=True)
    target = source_root / "dlls" / "win32u" / "window.c"
    if not target.is_file():
        raise FileNotFoundError(f"Wine win32u source not found: {target}")

    content = target.read_text(encoding="utf-8")
    old_count = content.count(OLD)
    new_count = content.count(NEW)
    if old_count == 0 and new_count == 1:
        print("Wine virtual-desktop redraw guard already applied.")
        return False
    if old_count != 1 or new_count != 0:
        raise RuntimeError(
            "Unexpected Wine win32u/window.c source: "
            f"old guard count={old_count}, patched guard count={new_count}; "
            "refusing an ambiguous patch."
        )

    anchor = "parent = NtUserGetAncestor( winpos->hwnd, GA_PARENT );"
    if content.count(anchor) != 1:
        raise RuntimeError("Expected a single virtual-desktop parent lookup was not found.")

    updated = content.replace(OLD, NEW, 1)
    if updated.count(OLD) != 0 or updated.count(NEW) != 1:
        raise RuntimeError("Wine redraw guard verification failed after patching.")
    target.write_text(updated, encoding="utf-8", newline="\n")
    print("Applied Wine virtual-desktop redraw guard in dlls/win32u/window.c.")
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source_root", type=Path, help="Extracted Wine source directory")
    args = parser.parse_args()
    try:
        patch(args.source_root)
    except (OSError, RuntimeError) as error:
        parser.exit(2, f"ERROR: {error}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
