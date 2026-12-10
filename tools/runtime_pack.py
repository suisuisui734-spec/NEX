#!/usr/bin/env python3
"""Build and verify NEX Runtime Pack (.nexpak) archives using only Python's stdlib.

Format v2 stores every filesystem object as an ordinary ZIP payload plus explicit
metadata. Symlink and hardlink payloads are their UTF-8 link targets; ZIP itself
never interprets them as links.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import stat
import sys
import zipfile
from pathlib import Path, PurePosixPath

FORMAT = "nex-runtime-pack"
FORMAT_VERSION = 2
MAX_FILE_BYTES = 1_073_741_824
MAX_ARCHIVE_BYTES = 2_147_483_648
MAX_TOTAL_BYTES = 3_221_225_472
MAX_LINK_BYTES = 4096
MAX_MANIFEST_BYTES = 8 * 1024 * 1024
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{1,63}$")
VERSION_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}$")
COMPONENTS = {
    "proot": ("proot-android", "android-native"),
    "rootfs": ("linux-glibc-rootfs", "rootfs-data"),
    "box64": ("box64", "proot-host"),
    "wine": ("wine-wow64", "box64-guest"),
}
ENTRY_TYPES = {"regular", "directory", "symlink", "hardlink"}


class PackError(ValueError):
    pass


def safe_path(value: object) -> str:
    if not isinstance(value, str) or not value or "\\" in value or "\x00" in value:
        raise PackError("invalid archive path")
    path = PurePosixPath(value)
    if path.is_absolute() or any(part in ("", ".", "..") for part in path.parts):
        raise PackError(f"unsafe archive path: {value!r}")
    guest_rootfs_path = value.startswith("rootfs/")
    drive_like_segment = any(re.match(r"^[A-Za-z]:", part) for part in path.parts)
    # Debian multiarch package metadata legitimately uses names such as
    # gcc-12-base:arm64.list inside the Linux guest rootfs. Keep host paths
    # strict, and still reject drive-qualified Windows path segments.
    if ((":" in value and not guest_rootfs_path) or drive_like_segment
            or value != path.as_posix()):
        raise PackError(f"non-canonical archive path: {value!r}")
    return value


def validate_rootfs_symlink_target(path: str, target: str) -> None:
    """Reject symlink targets that climb above the Linux guest root."""
    if not path.startswith("rootfs/"):
        raise PackError(f"rootfs symlink has an invalid object path: {path}")
    guest_path = path[len("rootfs/"):]
    parent = PurePosixPath(guest_path).parent
    candidate = target.lstrip("/") if target.startswith("/") else (parent / target).as_posix()
    depth = 0
    for segment in candidate.split("/"):
        if segment in ("", "."):
            continue
        if segment == "..":
            if depth == 0:
                raise PackError(f"rootfs symlink escapes the guest root: {path}")
            depth -= 1
        else:
            depth += 1


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _record(path: str, entry_type: str, payload: bytes, mode: int,
            link_target: str | None = None) -> dict:
    record = {
        "path": path,
        "type": entry_type,
        "mode": mode & 0o777,
        "size_bytes": len(payload),
        "sha256": sha256_bytes(payload),
        "executable": entry_type == "regular" and bool(mode & 0o111),
        "_payload": payload,
    }
    if link_target is not None:
        record["link_target"] = link_target
    return record

def _record_regular(path: str, source: Path, mode: int) -> dict:
    size = source.stat().st_size
    if size > MAX_FILE_BYTES:
        raise PackError(f"file exceeds the 1 GiB limit: {path}")
    return {
        "path": path,
        "type": "regular",
        "mode": mode & 0o777,
        "size_bytes": size,
        "sha256": sha256_file(source),
        "executable": bool(mode & 0o111),
        "_source": source,
    }


def _walk_error(error: OSError) -> None:
    raise PackError(f"cannot scan runtime filesystem tree: {error}") from error


def scan_component(root_resolved: Path, component_root: str, entrypoint: str | None) -> list[dict]:
    relative_root = safe_path(component_root)
    source_root = root_resolved.joinpath(*PurePosixPath(relative_root).parts)
    if source_root.is_symlink():
        raise PackError(f"component root must not be a symlink: {relative_root}")
    resolved_root = source_root.resolve(strict=True)
    if root_resolved not in resolved_root.parents or not resolved_root.is_dir():
        raise PackError(f"component root is not a directory inside staging root: {relative_root}")

    records: list[dict] = []
    inodes: dict[tuple[int, int], list[tuple[str, Path, os.stat_result]]] = {}

    for current, directories, filenames in os.walk(
        resolved_root, topdown=True, followlinks=False, onerror=_walk_error
    ):
        current_path = Path(current)
        for name in list(directories):
            path = current_path / name
            metadata = path.lstat()
            relative = path.relative_to(root_resolved).as_posix()
            if stat.S_ISLNK(metadata.st_mode):
                directories.remove(name)
                target = os.readlink(path)
                payload = target.encode("utf-8")
                if not target or len(payload) > MAX_LINK_BYTES or b"\x00" in payload:
                    raise PackError(f"invalid symlink target: {relative}")
                records.append(_record(relative, "symlink", payload, 0o777, target))
            elif stat.S_ISDIR(metadata.st_mode):
                records.append(_record(relative, "directory", b"", metadata.st_mode))
            else:
                directories.remove(name)
                raise PackError(f"unsupported filesystem object: {relative}")

        for name in filenames:
            path = current_path / name
            metadata = path.lstat()
            relative = path.relative_to(root_resolved).as_posix()
            if stat.S_ISLNK(metadata.st_mode):
                target = os.readlink(path)
                payload = target.encode("utf-8")
                if not target or len(payload) > MAX_LINK_BYTES or b"\x00" in payload:
                    raise PackError(f"invalid symlink target: {relative}")
                records.append(_record(relative, "symlink", payload, 0o777, target))
            elif stat.S_ISREG(metadata.st_mode):
                inode_key = (metadata.st_dev, metadata.st_ino)
                inodes.setdefault(inode_key, []).append((relative, path, metadata))
            else:
                raise PackError(f"unsupported special file in pack source: {relative}")

    for inode_paths in inodes.values():
        inode_paths.sort(key=lambda item: item[0])
        primary_path, primary_source, primary_stat = inode_paths[0]
        records.append(_record_regular(primary_path, primary_source, primary_stat.st_mode))
        for alias_path, _, alias_stat in inode_paths[1:]:
            target = primary_path
            payload = target.encode("utf-8")
            records.append(_record(alias_path, "hardlink", payload, alias_stat.st_mode, target))

    # Parent directories precede their children; the lexical order makes hardlink
    # targets deterministic and ensures the primary inode name precedes its aliases.
    records.sort(key=lambda item: (item["type"] == "hardlink", item["path"].count("/"), item["path"], item["type"]))
    for record in records:
        if record["type"] == "regular" and record["path"] == entrypoint:
            record["executable"] = True
            record["mode"] |= 0o111
    return records


def validate_manifest(manifest: object) -> tuple[dict, list[dict]]:
    if not isinstance(manifest, dict):
        raise PackError("manifest root must be an object")
    if manifest.get("format") != FORMAT or manifest.get("format_version") != FORMAT_VERSION:
        raise PackError("unsupported runtime pack format")
    pack_id = manifest.get("pack_id")
    version = manifest.get("version")
    if not isinstance(pack_id, str) or not ID_RE.fullmatch(pack_id):
        raise PackError("invalid pack_id")
    if not isinstance(version, str) or not VERSION_RE.fullmatch(version):
        raise PackError("invalid pack version")

    target = manifest.get("target")
    if not isinstance(target, dict):
        raise PackError("target must be an object")
    if target.get("os") != "android" or target.get("abi") != "arm64-v8a":
        raise PackError("runtime pack target must be Android arm64-v8a")
    if target.get("host_libc") != "bionic" or target.get("runtime_libc") != "glibc":
        raise PackError("Android host must use Bionic with a separate Linux glibc rootfs")
    min_api = target.get("min_api")
    if not isinstance(min_api, int) or isinstance(min_api, bool) or min_api < 26:
        raise PackError("min_api must be an integer >= 26")
    max_api = target.get("max_api")
    if max_api is not None and (
        not isinstance(max_api, int) or isinstance(max_api, bool) or max_api < min_api
    ):
        raise PackError("max_api must be an integer >= min_api")

    components = manifest.get("components")
    if not isinstance(components, list):
        raise PackError("components must be an array")
    seen_ids: set[str] = set()
    seen_paths: set[str] = set()
    files: list[dict] = []
    files_by_path: dict[str, dict] = {}
    total_size = 0

    for component in components:
        if not isinstance(component, dict):
            raise PackError("component must be an object")
        component_id = component.get("id")
        if not isinstance(component_id, str) or component_id not in COMPONENTS or component_id in seen_ids:
            raise PackError(f"unsupported or duplicate component id: {component_id!r}")
        seen_ids.add(component_id)
        expected_kind, expected_execution = COMPONENTS[component_id]
        if component.get("kind") != expected_kind or component.get("execution") != expected_execution:
            raise PackError(f"component {component_id} has invalid kind or execution mode")
        if not isinstance(component.get("version"), str) or not VERSION_RE.fullmatch(component["version"]):
            raise PackError(f"component {component_id} has an invalid version")
        if not isinstance(component.get("required"), bool):
            raise PackError(f"component {component_id} required must be boolean")

        if component_id == "proot":
            if component.get("host_abi") != "arm64-v8a" or component.get("libc") != "bionic":
                raise PackError("PRoot launcher must be built for Android arm64-v8a/Bionic")
        elif component_id == "box64":
            if component.get("host_abi") != "aarch64-linux-gnu" or component.get("libc") != "glibc":
                raise PackError("Box64 must be an AArch64 glibc Linux binary inside PRoot")
        elif component_id == "wine":
            if component.get("guest_abi") != "x86_64-linux-gnu":
                raise PackError("Wine guest runtime must declare x86_64-linux-gnu")

        if component_id == "rootfs" and component.get("filesystem_format") != "nex-fs-objects-v1":
            raise PackError("rootfs must declare nex-fs-objects-v1 metadata preservation")
        entries = component.get("files")
        if not isinstance(entries, list):
            raise PackError(f"component {component_id} files must be an array")
        if not entries and component_id not in ("box64", "wine"):
            raise PackError(f"component {component_id} must list filesystem objects")
        if component_id in ("box64", "wine") and entries:
            raise PackError(f"{component_id} is metadata-only; its executable must be owned by rootfs")

        for item in entries:
            if not isinstance(item, dict):
                raise PackError("filesystem entry must be an object")
            path = safe_path(item.get("path"))
            kind = item.get("type")
            if kind not in ENTRY_TYPES:
                raise PackError(f"unsupported filesystem object type for {path}")
            if component_id == "rootfs" and not path.startswith("rootfs/"):
                raise PackError("rootfs objects must live under rootfs/")
            if component_id == "proot" and path.startswith("rootfs/"):
                raise PackError("PRoot host files must stay outside rootfs/")
            if path == "manifest.json" or path in seen_paths:
                raise PackError(f"duplicate or reserved package path: {path}")
            seen_paths.add(path)

            size = item.get("size_bytes")
            digest = item.get("sha256")
            mode = item.get("mode")
            executable = item.get("executable")
            if not isinstance(size, int) or isinstance(size, bool) or size < 0 or size > MAX_FILE_BYTES:
                raise PackError(f"invalid size for {path}")
            if not isinstance(digest, str) or not SHA256_RE.fullmatch(digest):
                raise PackError(f"invalid SHA-256 for {path}")
            if not isinstance(mode, int) or isinstance(mode, bool) or mode < 0 or mode > 0o777:
                raise PackError(f"invalid permission mode for {path}")
            if not isinstance(executable, bool):
                raise PackError(f"executable must be boolean for {path}")
            if kind == "directory" and (size != 0 or executable):
                raise PackError(f"directory entry must be empty and non-executable: {path}")
            if kind in ("symlink", "hardlink"):
                target_value = item.get("link_target")
                if not isinstance(target_value, str) or not target_value or "\x00" in target_value:
                    raise PackError(f"invalid link target for {path}")
                if len(target_value.encode("utf-8")) > MAX_LINK_BYTES or size == 0:
                    raise PackError(f"link target is too large or empty: {path}")
                if kind == "symlink" and component_id == "rootfs":
                    validate_rootfs_symlink_target(path, target_value)
                if kind == "hardlink":
                    safe_target = safe_path(target_value)
                    if component_id != "rootfs" or not safe_target.startswith("rootfs/"):
                        raise PackError("hardlinks may only point to another rootfs object")
            elif "link_target" in item:
                raise PackError(f"non-link filesystem object declares link_target: {path}")
            if kind == "regular" and executable != bool(mode & 0o111):
                raise PackError(f"executable flag does not match mode bits: {path}")
            if kind != "regular" and executable:
                raise PackError(f"only regular files may be executable: {path}")

            total_size += size
            if total_size > MAX_TOTAL_BYTES:
                raise PackError("expanded runtime pack exceeds the 3 GiB safety limit")
            flat = dict(item)
            flat["component_id"] = component_id
            files.append(flat)
            files_by_path[path] = flat

    required = {"proot", "rootfs", "box64", "wine"}
    if not required.issubset(seen_ids):
        raise PackError("a runnable pack requires PRoot, Linux rootfs, Box64 and Wine")
    component_map = {component["id"]: component for component in components}
    for component_id in required:
        if component_map[component_id].get("required") is not True:
            raise PackError(f"{component_id} must be marked required")

    proot_entry = component_map["proot"].get("entrypoint")
    proot_record = files_by_path.get(proot_entry)
    if not proot_record or proot_record["type"] != "regular" or not proot_record["executable"]:
        raise PackError("PRoot entrypoint must be an executable regular file")
    for component_id in ("box64", "wine"):
        entrypoint = safe_path(component_map[component_id].get("entrypoint"))
        record = files_by_path.get(entrypoint)
        if not record or record["component_id"] != "rootfs" or record["type"] != "regular" or not record["executable"]:
            raise PackError(f"{component_id} entrypoint must be an executable regular file owned by rootfs")

    for item in files:
        if item["type"] == "hardlink":
            target = files_by_path.get(item["link_target"])
            if (not target or target["type"] != "regular" or
                    target["component_id"] != "rootfs" or target["mode"] != item["mode"]):
                raise PackError(f"hardlink target must be a same-mode rootfs regular file: {item['path']}")
    return manifest, files


def _archive_name(item: dict) -> str:
    return item["path"] + "/" if item["type"] == "directory" else item["path"]


def _payload_from_archive(archive: zipfile.ZipFile, item: dict) -> bytes:
    return archive.read(_archive_name(item))


def _hash_archive_entry(archive: zipfile.ZipFile, name: str) -> tuple[str, int]:
    digest = hashlib.sha256()
    size = 0
    with archive.open(name, "r") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            size += len(block)
            digest.update(block)
    return digest.hexdigest(), size


def verify_archive(package: Path, expected_sha256: str) -> dict:
    expected = expected_sha256.lower()
    if not SHA256_RE.fullmatch(expected):
        raise PackError("an out-of-band 64-character SHA-256 digest is required")
    if package.stat().st_size > MAX_ARCHIVE_BYTES:
        raise PackError("runtime pack archive exceeds the 2 GiB safety limit")
    actual_archive_hash = sha256_file(package)
    if actual_archive_hash != expected:
        raise PackError("archive SHA-256 does not match the trusted release digest")

    try:
        archive = zipfile.ZipFile(package, "r")
    except zipfile.BadZipFile as error:
        raise PackError("package is not a valid ZIP archive") from error

    with archive:
        entries: dict[str, zipfile.ZipInfo] = {}
        for info in archive.infolist():
            name = info.filename
            if name in entries:
                raise PackError(f"duplicate ZIP entry: {name}")
            raw_name = name[:-1] if name.endswith("/") else name
            safe_path(raw_name)
            mode = (info.external_attr >> 16) & 0xFFFF
            if stat.S_ISLNK(mode):
                raise PackError(f"ZIP-level symbolic links are forbidden: {name}")
            entries[name] = info

        manifest_info = entries.get("manifest.json")
        if manifest_info is None or manifest_info.is_dir() or manifest_info.file_size > MAX_MANIFEST_BYTES:
            raise PackError("manifest.json is missing or too large")
        try:
            manifest = json.loads(archive.read(manifest_info).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise PackError("manifest.json is not valid UTF-8 JSON") from error

        manifest, files = validate_manifest(manifest)
        expected_names = {_archive_name(item) for item in files}
        for name, info in entries.items():
            if name != "manifest.json" and name not in expected_names:
                raise PackError(f"undeclared archive object: {name}")
        for item in files:
            name = _archive_name(item)
            info = entries.get(name)
            if info is None or info.file_size != item["size_bytes"]:
                raise PackError(f"missing filesystem object or size mismatch: {item['path']}")
            if (item["type"] == "directory") != info.is_dir():
                raise PackError(f"directory metadata mismatch: {item['path']}")
            actual_hash, actual_size = _hash_archive_entry(archive, name)
            if actual_size != item["size_bytes"] or actual_hash != item["sha256"]:
                raise PackError(f"filesystem object checksum mismatch: {item['path']}")
            if item["type"] in ("symlink", "hardlink"):
                payload = archive.read(name)
                if payload.decode("utf-8") != item["link_target"]:
                    raise PackError(f"link payload does not match target metadata: {item['path']}")

        component_map = {component["id"]: component for component in manifest["components"]}
        files_by_path = {item["path"]: item for item in files}
        for component_id, machine in (("proot", 183), ("box64", 183), ("wine", 62)):
            item = files_by_path[component_map[component_id]["entrypoint"]]
            with archive.open(_archive_name(item), "r") as stream:
                header = stream.read(20)
            actual = int.from_bytes(header[18:20], "little") if (
                len(header) >= 20 and header[:4] == b"\x7fELF" and
                header[4] == 2 and header[5] == 1
            ) else -1
            if actual != machine:
                expected_name = "AArch64" if machine == 183 else "x86_64"
                raise PackError(f"{component_id} entrypoint must be a 64-bit {expected_name} ELF")

    return {
        "pack_id": manifest["pack_id"],
        "version": manifest["version"],
        "archive_sha256": actual_archive_hash,
        "filesystem_objects": len(files),
        "expanded_payload_bytes": sum(item["size_bytes"] for item in files),
    }


def build_archive(descriptor_path: Path, root: Path, output: Path) -> str:
    try:
        descriptor = json.loads(descriptor_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise PackError(f"cannot read descriptor: {error}") from error
    if not isinstance(descriptor, dict):
        raise PackError("descriptor root must be an object")
    components = descriptor.get("components")
    if not isinstance(components, list):
        raise PackError("descriptor components must be an array")

    root_resolved = root.resolve(strict=True)
    manifest = {
        "format": FORMAT,
        "format_version": FORMAT_VERSION,
        "pack_id": descriptor.get("pack_id"),
        "version": descriptor.get("version"),
        "target": descriptor.get("target"),
        "components": [],
    }
    archive_sources: dict[str, bytes | Path] = {}

    for component in components:
        if not isinstance(component, dict):
            raise PackError("descriptor component must be an object")
        if "root" in component and "files" in component:
            raise PackError("descriptor component must use either root or files, not both")
        if "root" not in component:
            if component.get("id") not in ("box64", "wine") or component.get("files", []) != []:
                raise PackError("proot and rootfs require recursive filesystem roots")
            records = []
        else:
            records = scan_component(
                root_resolved, component["root"], component.get("entrypoint"))
        component_id = component.get("id")
        files_out = []
        for record in records:
            payload = record.pop("_payload", None)
            source = record.pop("_source", None)
            path = record["path"]
            if path in archive_sources:
                raise PackError(f"duplicate package path: {path}")
            archive_sources[path] = source if source is not None else payload
            files_out.append(record)
        normalized = {key: value for key, value in component.items() if key != "root"}
        normalized["files"] = files_out
        if component_id == "rootfs":
            normalized["filesystem_format"] = "nex-fs-objects-v1"
        manifest["components"].append(normalized)

    _, flat_files = validate_manifest(manifest)
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(output.suffix + ".tmp")
    try:
        with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_STORED) as archive:
            manifest_payload = json.dumps(
                manifest, sort_keys=True, separators=(",", ":")
            ).encode("utf-8")
            if len(manifest_payload) > MAX_MANIFEST_BYTES:
                raise PackError("runtime pack manifest exceeds the 8 MiB safety limit")
            archive.writestr("manifest.json", manifest_payload)
            for item in flat_files:
                name = _archive_name(item)
                source = archive_sources[item["path"]]
                if isinstance(source, Path):
                    archive.write(source, name)
                else:
                    archive.writestr(name, source)
        temporary.replace(output)
        digest = sha256_file(output)
        verify_archive(output, digest)
        return digest
    except Exception:
        if output.exists():
            output.unlink()
        raise
    finally:
        if temporary.exists():
            temporary.unlink()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    build_cmd = commands.add_parser("build", help="build a .nexpak archive")
    build_cmd.add_argument("--descriptor", required=True, type=Path)
    build_cmd.add_argument("--root", required=True, type=Path)
    build_cmd.add_argument("--output", required=True, type=Path)
    verify_cmd = commands.add_parser("verify", help="verify a .nexpak archive")
    verify_cmd.add_argument("--package", required=True, type=Path)
    verify_cmd.add_argument("--expected-sha256", required=True)
    args = parser.parse_args()
    try:
        if args.command == "build":
            digest = build_archive(args.descriptor, args.root, args.output)
            print(json.dumps(verify_archive(args.output, digest), indent=2))
            print(f"Trusted release digest (publish out-of-band): {digest}")
        else:
            print(json.dumps(verify_archive(args.package, args.expected_sha256), indent=2))
        return 0
    except (OSError, PackError, zipfile.BadZipFile) as error:
        print(f"runtime-pack error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
