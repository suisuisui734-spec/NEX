#!/usr/bin/env python3
"""Build and verify NEX Runtime Pack (.nexpak) archives using only Python's stdlib."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import stat
import sys
import zipfile
from pathlib import Path, PurePosixPath

FORMAT = "nex-runtime-pack"
FORMAT_VERSION = 1
MAX_FILE_BYTES = 1_073_741_824
MAX_TOTAL_BYTES = 3_221_225_472
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{1,63}$")
VERSION_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}$")
COMPONENTS = {
    "proot": ("proot-android", "android-native"),
    "rootfs": ("linux-glibc-rootfs", "rootfs-data"),
    "box64": ("box64", "proot-host"),
    "wine": ("wine-wow64", "box64-guest"),
}


class PackError(ValueError):
    pass


def safe_path(value: object) -> str:
    if not isinstance(value, str) or not value or "\\" in value or "\x00" in value:
        raise PackError("invalid archive path")
    path = PurePosixPath(value)
    if path.is_absolute() or any(part in ("", ".", "..") for part in path.parts):
        raise PackError(f"unsafe archive path: {value!r}")
    if ":" in value or value != path.as_posix():
        raise PackError(f"non-canonical archive path: {value!r}")
    return value


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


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
    flat_files: list[dict] = []
    total_size = 0

    for component in components:
        if not isinstance(component, dict):
            raise PackError("component must be an object")
        component_id = component.get("id")
        if component_id not in COMPONENTS or component_id in seen_ids:
            raise PackError(f"unsupported or duplicate component id: {component_id!r}")
        seen_ids.add(component_id)
        expected_kind, expected_execution = COMPONENTS[component_id]
        if component.get("kind") != expected_kind:
            raise PackError(f"component {component_id} has an invalid kind")
        if component.get("execution") != expected_execution:
            raise PackError(f"component {component_id} has an invalid execution mode")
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

        files = component.get("files")
        if not isinstance(files, list):
            raise PackError(f"component {component_id} files must be an array")
        if not files and component_id not in ("box64", "wine"):
            raise PackError(f"component {component_id} must list files")
        if component_id in ("box64", "wine") and files:
            raise PackError(f"{component_id} is metadata-only; its executable must be owned by rootfs")
        component_paths: set[str] = set()
        for item in files:
            if not isinstance(item, dict):
                raise PackError("file record must be an object")
            path = safe_path(item.get("path"))
            if component_id == "rootfs" and not path.startswith("rootfs/"):
                raise PackError("rootfs component files must live under rootfs/")
            if component_id == "proot" and path.startswith("rootfs/"):
                raise PackError("PRoot host files must stay outside rootfs/")
            if path == "manifest.json" or path in seen_paths:
                raise PackError(f"duplicate or reserved package path: {path}")
            seen_paths.add(path)
            component_paths.add(path)
            size = item.get("size_bytes")
            digest = item.get("sha256")
            executable = item.get("executable")
            if not isinstance(size, int) or isinstance(size, bool) or not 0 < size <= MAX_FILE_BYTES:
                raise PackError(f"invalid size for {path}")
            if not isinstance(digest, str) or not SHA256_RE.fullmatch(digest):
                raise PackError(f"invalid SHA-256 for {path}")
            if not isinstance(executable, bool):
                raise PackError(f"executable must be boolean for {path}")
            total_size += size
            if total_size > MAX_TOTAL_BYTES:
                raise PackError("expanded runtime pack exceeds the 3 GiB safety limit")
            flat_files.append({
                "component_id": component_id,
                "path": path,
                "size_bytes": size,
                "sha256": digest,
                "executable": executable,
            })

        if component_id in ("proot", "box64", "wine"):
            entrypoint = safe_path(component.get("entrypoint"))
            if component_id == "proot":
                entrypoint_record = next((f for f in files if f.get("path") == entrypoint), None)
                if entrypoint_record is None or entrypoint_record.get("executable") is not True:
                    raise PackError("PRoot entrypoint must be an executable file in its component")
            elif not entrypoint.startswith("rootfs/"):
                raise PackError(f"{component_id} entrypoint must live inside rootfs/")
        elif "entrypoint" in component:
            raise PackError(f"rootfs data component {component_id} must not define an entrypoint")

    files_by_path = {item["path"]: item for item in flat_files}
    for component_id in ("box64", "wine"):
        entrypoint = next(component["entrypoint"] for component in components
                          if component["id"] == component_id)
        entrypoint_record = files_by_path.get(entrypoint)
        if entrypoint_record is None or entrypoint_record["executable"] is not True:
            raise PackError(f"{component_id} entrypoint must be an executable file declared by rootfs")

    required_ids = {"proot", "rootfs", "box64", "wine"}
    if not required_ids.issubset(seen_ids):
        raise PackError("a runnable pack requires PRoot, Linux rootfs, Box64 and Wine")
    for required_id in required_ids:
        if not any(component.get("id") == required_id and component.get("required")
                   for component in components):
            raise PackError(f"{required_id} must be marked required")
    return manifest, flat_files


def verify_archive(package: Path, expected_sha256: str) -> dict:
    expected = expected_sha256.lower()
    if not SHA256_RE.fullmatch(expected):
        raise PackError("an out-of-band 64-character SHA-256 digest is required")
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
            if name.endswith("/"):
                safe_path(name[:-1])
            else:
                safe_path(name)
            mode = (info.external_attr >> 16) & 0xFFFF
            if stat.S_ISLNK(mode):
                raise PackError(f"symbolic links are not allowed: {name}")
            entries[name] = info

        manifest_info = entries.get("manifest.json")
        if manifest_info is None or manifest_info.is_dir() or manifest_info.file_size > 262_144:
            raise PackError("manifest.json is missing or too large")
        try:
            manifest = json.loads(archive.read(manifest_info).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise PackError("manifest.json is not valid UTF-8 JSON") from error

        manifest, files = validate_manifest(manifest)
        expected_files = {item["path"] for item in files}
        for name, info in entries.items():
            if info.is_dir():
                if not any(path.startswith(name) for path in expected_files):
                    raise PackError(f"undeclared directory entry: {name}")
                continue
            if name != "manifest.json" and name not in expected_files:
                raise PackError(f"undeclared file in package: {name}")

        for item in files:
            info = entries.get(item["path"])
            if info is None or info.is_dir() or info.file_size != item["size_bytes"]:
                raise PackError(f"missing file or size mismatch: {item['path']}")
            digest = hashlib.sha256()
            with archive.open(info, "r") as stream:
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(block)
            if digest.hexdigest() != item["sha256"]:
                raise PackError(f"file checksum mismatch: {item['path']}")

        component_map = {component["id"]: component for component in manifest["components"]}
        for component_id, expected_machine in (("proot", 183), ("box64", 183), ("wine", 62)):
            entrypoint = component_map[component_id]["entrypoint"]
            with archive.open(entries[entrypoint], "r") as stream:
                header = stream.read(20)
            actual_machine = int.from_bytes(header[18:20], "little") if (
                len(header) >= 20 and header[:4] == b"\x7fELF" and
                header[4] == 2 and header[5] == 1
            ) else -1
            if actual_machine != expected_machine:
                expected_name = "AArch64" if expected_machine == 183 else "x86_64"
                raise PackError(f"{component_id} entrypoint must be a 64-bit {expected_name} ELF")

    return {
        "pack_id": manifest["pack_id"],
        "version": manifest["version"],
        "archive_sha256": actual_archive_hash,
        "files": len(files),
        "expanded_bytes": sum(item["size_bytes"] for item in files),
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

    manifest = {
        "format": FORMAT,
        "format_version": FORMAT_VERSION,
        "pack_id": descriptor.get("pack_id"),
        "version": descriptor.get("version"),
        "target": descriptor.get("target"),
        "components": [],
    }
    root_resolved = root.resolve(strict=True)
    for component in components:
        if not isinstance(component, dict):
            raise PackError("descriptor component must be an object")
        if "root" in component and "files" in component:
            raise PackError("descriptor component must use either root or files, not both")

        source_records: list[dict] = []
        component_root = component.get("root")
        if component_root is not None:
            root_relative = safe_path(component_root)
            source_directory = root_resolved.joinpath(*PurePosixPath(root_relative).parts)
            if source_directory.is_symlink():
                raise PackError(f"component root must not be a symlink: {root_relative}")
            resolved_directory = source_directory.resolve(strict=True)
            if root_resolved not in resolved_directory.parents or not resolved_directory.is_dir():
                raise PackError(f"component root is not a directory inside the staging root: {root_relative}")
            entrypoint = component.get("entrypoint")
            for candidate in sorted(resolved_directory.rglob("*")):
                if candidate.is_symlink():
                    raise PackError(f"symlinks are not allowed in runtime sources: {candidate}")
                if candidate.is_dir():
                    continue
                resolved = candidate.resolve(strict=True)
                if root_resolved not in resolved.parents or not resolved.is_file():
                    raise PackError(f"runtime source escapes staging root: {candidate}")
                relative = candidate.relative_to(root_resolved).as_posix()
                executable = relative == entrypoint or bool(resolved.stat().st_mode & 0o111)
                source_records.append({"path": relative, "executable": executable})
        else:
            records = component.get("files")
            if not isinstance(records, list):
                raise PackError("descriptor component must declare root or a files array")
            source_records = records

        files_out = []
        for source_record in source_records:
            if not isinstance(source_record, dict):
                raise PackError("descriptor file record must be an object")
            relative = safe_path(source_record.get("path"))
            source = root_resolved.joinpath(*PurePosixPath(relative).parts)
            resolved = source.resolve(strict=True)
            if root_resolved not in resolved.parents or not resolved.is_file() or source.is_symlink():
                raise PackError(f"source file escapes pack root or is not a regular file: {relative}")
            size = resolved.stat().st_size
            if size <= 0 or size > MAX_FILE_BYTES:
                raise PackError(f"file size outside allowed bounds: {relative}")
            files_out.append({
                "path": relative,
                "size_bytes": size,
                "sha256": sha256_file(resolved),
                "executable": source_record.get("executable", False),
            })
        normalized = {
            key: value for key, value in component.items()
            if key not in ("files", "root")
        }
        normalized["files"] = files_out
        manifest["components"].append(normalized)

    _, flat_files = validate_manifest(manifest)
    output.parent.mkdir(parents=True, exist_ok=True)
    temp_output = output.with_suffix(output.suffix + ".tmp")
    try:
        with zipfile.ZipFile(temp_output, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("manifest.json", json.dumps(
                manifest, indent=2, sort_keys=True
            ).encode("utf-8"))
            for item in flat_files:
                source = root_resolved.joinpath(*PurePosixPath(item["path"]).parts)
                archive.write(source, item["path"])
        temp_output.replace(output)
        digest = sha256_file(output)
        verify_archive(output, digest)
        return digest
    except Exception:
        if output.exists():
            output.unlink()
        raise
    finally:
        if temp_output.exists():
            temp_output.unlink()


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
            summary = verify_archive(args.output, digest)
            print(json.dumps(summary, indent=2))
            print(f"Trusted release digest (publish out-of-band): {digest}")
        else:
            print(json.dumps(verify_archive(args.package, args.expected_sha256), indent=2))
        return 0
    except (OSError, PackError, zipfile.BadZipFile) as error:
        print(f"runtime-pack error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
