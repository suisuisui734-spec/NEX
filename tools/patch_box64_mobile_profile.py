#!/usr/bin/env python3
"""Apply NEX's conservative ARM64 mobile CPU visibility profile to Box64."""

from __future__ import annotations

import argparse
import re
from pathlib import Path


SECTION_RE = re.compile(r"^\s*\[([^]]+)\]\s*(?:[;#].*)?$")
SETTING_RE = re.compile(r"^\s*BOX64_MAXCPU\s*=", re.IGNORECASE)
TARGET_SECTIONS = ("wine", "wine64")


def patch_text(source: str, max_cpu: int = 8) -> str:
    if max_cpu < 1 or max_cpu > 64:
        raise ValueError("max_cpu must be between 1 and 64")

    lines = source.splitlines()
    sections: dict[str, list[int]] = {}
    current: str | None = None
    for index, line in enumerate(lines):
        match = SECTION_RE.match(line)
        if match:
            current = match.group(1).strip().lower()
            sections.setdefault(current, []).append(index)
        elif current in TARGET_SECTIONS and SETTING_RE.match(line):
            # Keep the index of the existing CPU limit in its target section.
            sections.setdefault(current + "__settings", []).append(index)

    for target in TARGET_SECTIONS:
        headers = sections.get(target, [])
        if len(headers) != 1:
            raise ValueError(
                f"expected exactly one [{target}] section; found {len(headers)}"
            )

        settings = sections.get(target + "__settings", [])
        if len(settings) > 1:
            raise ValueError(
                f"expected at most one BOX64_MAXCPU setting in [{target}]; "
                f"found {len(settings)}"
            )

    # Rebuild each target section independently so unrelated game profiles stay
    # byte-for-byte unchanged apart from the file's normalized final newline.
    output: list[str] = []
    current = None
    inserted: set[str] = set()
    for line in lines:
        match = SECTION_RE.match(line)
        if match:
            if current in TARGET_SECTIONS and current not in inserted:
                trailing_blanks: list[str] = []
                while output and not output[-1].strip():
                    trailing_blanks.insert(0, output.pop())
                output.append(f"BOX64_MAXCPU={max_cpu} # NEX ARM64 mobile profile")
                output.extend(trailing_blanks)
                inserted.add(current)
            current = match.group(1).strip().lower()
            output.append(line)
            continue

        if current in TARGET_SECTIONS and SETTING_RE.match(line):
            output.append(f"BOX64_MAXCPU={max_cpu} # NEX ARM64 mobile profile")
            inserted.add(current)
        else:
            output.append(line)

    if current in TARGET_SECTIONS and current not in inserted:
        output.append(f"BOX64_MAXCPU={max_cpu} # NEX ARM64 mobile profile")
        inserted.add(current)

    if inserted != set(TARGET_SECTIONS):
        missing = sorted(set(TARGET_SECTIONS) - inserted)
        raise ValueError("failed to update target profile(s): " + ", ".join(missing))

    return "\n".join(output) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path, help="Box64 .box64rc configuration file")
    parser.add_argument("--max-cpu", type=int, default=8)
    args = parser.parse_args()

    try:
        original = args.config.read_text(encoding="utf-8")
        patched = patch_text(original, args.max_cpu)
        args.config.write_text(patched, encoding="utf-8", newline="\n")
    except (OSError, UnicodeError, ValueError) as error:
        parser.error(str(error))

    print(
        f"Updated [wine] and [wine64] BOX64_MAXCPU={args.max_cpu} "
        f"in {args.config}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
