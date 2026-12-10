#!/usr/bin/env python3
"""Patch Wine 11's virtual-desktop redraw guard in fixup_swp_flags only."""
from __future__ import annotations

import argparse
from pathlib import Path

FUNCTION = "static BOOL fixup_swp_flags("
ANCHOR = "parent = NtUserGetAncestor( winpos->hwnd, GA_PARENT );"
OLD = "if (!is_window_visible( parent )) winpos->flags |= SWP_NOREDRAW;"
NEW = "if (parent && !is_window_visible( parent )) winpos->flags |= SWP_NOREDRAW;"


def _function_bounds(source: str) -> tuple[int, int]:
    if source.count(FUNCTION) != 1:
        raise RuntimeError("Expected exactly one fixup_swp_flags() definition.")
    start = source.index(FUNCTION)
    opening = source.find("{", start + len(FUNCTION))
    if opening < 0:
        raise RuntimeError("fixup_swp_flags() opening brace is missing.")

    depth = 0
    state = "code"
    escaped = False
    index = opening
    while index < len(source):
        char = source[index]
        next_char = source[index + 1] if index + 1 < len(source) else ""

        if state == "line_comment":
            if char == "\n":
                state = "code"
        elif state == "block_comment":
            if char == "*" and next_char == "/":
                state = "code"
                index += 1
        elif state in ("string", "character"):
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif (state == "string" and char == '"') or (
                state == "character" and char == "'"
            ):
                state = "code"
        else:
            if char == "/" and next_char == "/":
                state = "line_comment"
                index += 1
            elif char == "/" and next_char == "*":
                state = "block_comment"
                index += 1
            elif char == '"':
                state = "string"
            elif char == "'":
                state = "character"
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    return start, index + 1
        index += 1

    raise RuntimeError("fixup_swp_flags() body is not balanced.")


def patch(source_root: Path) -> bool:
    source_root = source_root.resolve(strict=True)
    target = source_root / "dlls" / "win32u" / "window.c"
    if not target.is_file():
        raise FileNotFoundError(f"Wine win32u source not found: {target}")

    content = target.read_text(encoding="utf-8")
    start, end = _function_bounds(content)
    function = content[start:end]
    old_count = function.count(OLD)
    new_count = function.count(NEW)
    anchor_count = function.count(ANCHOR)

    if old_count == 0 and new_count == 1 and anchor_count == 1:
        print("Wine virtual-desktop redraw guard already applied.")
        return False
    if old_count != 1 or new_count != 0 or anchor_count != 1:
        raise RuntimeError(
            "Unexpected fixup_swp_flags() source: "
            f"old guard={old_count}, patched guard={new_count}, "
            f"parent lookup={anchor_count}; refusing an ambiguous patch."
        )

    anchor_pos = function.index(ANCHOR)
    old_pos = function.index(OLD)
    if old_pos < anchor_pos:
        raise RuntimeError("Redraw guard appears before the parent lookup.")

    updated_function = function.replace(OLD, NEW, 1)
    if updated_function.count(OLD) != 0 or updated_function.count(NEW) != 1:
        raise RuntimeError("Wine redraw guard verification failed after patching.")
    updated = content[:start] + updated_function + content[end:]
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
