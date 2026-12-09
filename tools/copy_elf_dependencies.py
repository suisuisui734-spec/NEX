#!/usr/bin/env python3
"""Copy the recursive ELF shared-library dependency closure into a rootfs overlay."""
from __future__ import annotations
import os,shutil,sys
from pathlib import Path
if len(sys.argv)!=4:
    raise SystemExit("usage: copy_elf_dependencies.py INSTALL_ROOT OVERLAY_ROOT DEPENDENCY_LIST")
install_root=Path(sys.argv[1]).resolve()
overlay_root=Path(sys.argv[2]).resolve()
dependency_list=Path(sys.argv[3])
overlay_root.mkdir(parents=True,exist_ok=True)
copied_files=set(); copied_links=set()

def inside(path:Path,parent:Path)->bool:
    try:
        path.resolve(strict=False).relative_to(parent); return True
    except ValueError:
        return False

def copy_chain(source:Path)->None:
    source=Path(os.path.abspath(str(source)))
    visited=set()
    while True:
        key=str(source)
        if key in visited: raise SystemExit(f"symlink loop in dependency chain: {source}")
        visited.add(key)
        if not source.exists() and not source.is_symlink():
            raise SystemExit(f"missing ELF dependency: {source}")
        if inside(source,install_root): return
        if not source.is_absolute(): raise SystemExit(f"non-absolute dependency: {source}")
        relative=source.relative_to("/")
        if not relative.parts or relative.parts[0] not in ("lib","lib64","usr"):
            raise SystemExit(f"unexpected dependency outside Linux library paths: {source}")
        destination=overlay_root.joinpath(*relative.parts)
        destination.parent.mkdir(parents=True,exist_ok=True)
        if source.is_symlink():
            target_text=os.readlink(source); link_key=str(relative)
            if link_key not in copied_links:
                if destination.exists() or destination.is_symlink():
                    if not destination.is_symlink() or os.readlink(destination)!=target_text:
                        raise SystemExit(f"dependency overlay collision: {destination}")
                else:
                    os.symlink(target_text,destination)
                copied_links.add(link_key)
            target=Path(target_text)
            source=target if target.is_absolute() else source.parent/target
            source=Path(os.path.normpath(str(source)))
            continue
        if source.is_file():
            file_key=str(relative)
            if file_key not in copied_files:
                if not destination.exists(): shutil.copy2(source,destination,follow_symlinks=False)
                copied_files.add(file_key)
            return
        raise SystemExit(f"unsupported ELF dependency object: {source}")

dependencies=sorted({line.strip() for line in dependency_list.read_text(encoding="utf-8").splitlines()
                     if line.strip().startswith("/")})
for entry in dependencies: copy_chain(Path(entry))
print(f"Copied {len(copied_files)} x86_64 dependency files and {len(copied_links)} symlinks.")
