import hashlib
import json
import os
import tempfile
import unittest
import zipfile
from pathlib import Path

from runtime_pack import PackError, build_archive, verify_archive


def elf(machine: int) -> bytes:
    header = bytearray(64)
    header[:4] = b"\x7fELF"
    header[4] = 2
    header[5] = 1
    header[18:20] = machine.to_bytes(2, "little")
    return bytes(header)


class RuntimePackTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.rootfs = self.root / "rootfs"
        self.rootfs.mkdir()
        fixtures = {
            self.root / "components/proot/bin/proot": elf(183),
            self.rootfs / "usr/local/bin/box64": elf(183),
            self.rootfs / "opt/wine/bin/wine64": elf(62),
            self.rootfs / "usr/lib/libc.so.6": b"glibc-fixture",
        }
        for destination, payload in fixtures.items():
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(payload)
            if destination.name in {"proot", "box64", "wine64"}:
                destination.chmod(0o755)

        (self.rootfs / "usr/lib").mkdir(parents=True, exist_ok=True)
        (self.rootfs / "lib64").symlink_to("usr/lib")
        os.link(self.rootfs / "usr/lib/libc.so.6", self.rootfs / "usr/lib/libc-copy.so.6")

        self.descriptor = {
            "pack_id": "nex-test-runtime",
            "version": "0.2.0",
            "target": {
                "os": "android", "abi": "arm64-v8a", "host_libc": "bionic",
                "runtime_libc": "glibc", "min_api": 26
            },
            "components": [
                {
                    "id": "proot", "kind": "proot-android", "version": "test",
                    "required": True, "execution": "android-native",
                    "host_abi": "arm64-v8a", "libc": "bionic",
                    "root": "components/proot",
                    "entrypoint": "components/proot/bin/proot"
                },
                {
                    "id": "rootfs", "kind": "linux-glibc-rootfs", "version": "test",
                    "required": True, "execution": "rootfs-data", "root": "rootfs"
                },
                {
                    "id": "box64", "kind": "box64", "version": "test",
                    "required": True, "execution": "proot-host",
                    "host_abi": "aarch64-linux-gnu", "libc": "glibc",
                    "entrypoint": "rootfs/usr/local/bin/box64"
                },
                {
                    "id": "wine", "kind": "wine-wow64", "version": "test",
                    "required": True, "execution": "box64-guest",
                    "guest_abi": "x86_64-linux-gnu",
                    "entrypoint": "rootfs/opt/wine/bin/wine64"
                }
            ]
        }
        self.descriptor_path = self.root / "descriptor.json"
        self.descriptor_path.write_text(json.dumps(self.descriptor), encoding="utf-8")
        self.package = self.root / "runtime.nexpak"

    def tearDown(self):
        self.temp.cleanup()

    def build(self):
        return build_archive(self.descriptor_path, self.root, self.package)

    def test_build_verifies_filesystem_types_and_elf_abis(self):
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["pack_id"], "nex-test-runtime")
        self.assertGreaterEqual(result["filesystem_objects"], 8)

    def test_regular_file_and_directory_modes_are_preserved(self):
        os.chmod(self.rootfs / "usr/lib", 0o750)
        os.chmod(self.rootfs / "usr/lib/libc.so.6", 0o640)
        digest = self.build()
        with zipfile.ZipFile(self.package) as archive:
            manifest = json.loads(archive.read("manifest.json"))
        objects = {
            item["path"]: item
            for component in manifest["components"]
            for item in component["files"]
        }
        self.assertEqual(objects["rootfs/usr/lib"]["mode"], 0o750)
        regular = next(
            item for item in objects.values()
            if item["type"] == "regular" and item["path"].startswith("rootfs/usr/lib/")
        )
        self.assertEqual(regular["mode"], 0o640)

    def test_symlink_target_is_preserved_as_metadata(self):
        digest = self.build()
        with zipfile.ZipFile(self.package) as archive:
            manifest = json.loads(archive.read("manifest.json"))
        objects = {
            item["path"]: item
            for component in manifest["components"]
            for item in component["files"]
        }
        self.assertEqual(objects["rootfs/lib64"]["type"], "symlink")
        self.assertEqual(objects["rootfs/lib64"]["link_target"], "usr/lib")

    def test_hardlink_target_is_preserved_as_metadata(self):
        digest = self.build()
        with zipfile.ZipFile(self.package) as archive:
            manifest = json.loads(archive.read("manifest.json"))
        objects = {
            item["path"]: item
            for component in manifest["components"]
            for item in component["files"]
        }
        link = next(item for item in objects.values() if item["type"] == "hardlink")
        self.assertEqual(objects[link["link_target"]]["type"], "regular")
        rootfs_component = next(
            component for component in manifest["components"] if component["id"] == "rootfs"
        )
        self.assertIn(link, rootfs_component["files"])

    def test_requires_out_of_band_archive_digest(self):
        self.build()
        with self.assertRaisesRegex(PackError, "out-of-band"):
            verify_archive(self.package, "not-a-sha256")
        with self.assertRaisesRegex(PackError, "archive SHA-256"):
            verify_archive(self.package, "0" * 64)

    def test_rejects_path_traversal(self):
        self.descriptor["components"][0]["root"] = "../outside"
        self.descriptor_path.write_text(json.dumps(self.descriptor), encoding="utf-8")
        with self.assertRaisesRegex(PackError, "unsafe archive path"):
            self.build()

    def test_rejects_box64_wrong_abi(self):
        (self.rootfs / "usr/local/bin/box64").write_bytes(elf(62))
        with self.assertRaisesRegex(PackError, "AArch64"):
            self.build()

    def test_rejects_wine_wrong_abi(self):
        (self.rootfs / "opt/wine/bin/wine64").write_bytes(elf(183))
        with self.assertRaisesRegex(PackError, "x86_64"):
            self.build()

    def test_rejects_component_checksum_mismatch(self):
        digest = self.build()
        altered = self.root / "tampered.nexpak"
        with zipfile.ZipFile(self.package, "r") as source, zipfile.ZipFile(altered, "w") as target:
            for entry in source.infolist():
                payload = source.read(entry.filename)
                if entry.filename == "rootfs/opt/wine/bin/wine64":
                    payload = bytes([payload[0] ^ 0x01]) + payload[1:]
                target.writestr(entry.filename, payload)
        new_digest = hashlib.sha256(altered.read_bytes()).hexdigest()
        with self.assertRaisesRegex(PackError, "checksum mismatch|filesystem object checksum"):
            verify_archive(altered, new_digest)

    def test_rejects_undeclared_files(self):
        digest = self.build()
        altered = self.root / "extra.nexpak"
        with zipfile.ZipFile(self.package, "r") as source, zipfile.ZipFile(altered, "w") as target:
            for entry in source.infolist():
                target.writestr(entry.filename, source.read(entry.filename))
            target.writestr("unexpected.bin", b"extra")
        altered_digest = hashlib.sha256(altered.read_bytes()).hexdigest()
        with self.assertRaisesRegex(PackError, "undeclared"):
            verify_archive(altered, altered_digest)

    def test_rejects_rootfs_symlink_that_escapes_guest_root(self):
        escape = self.rootfs / "usr/lib/escape"
        escape.symlink_to("../../../outside")
        with self.assertRaisesRegex(PackError, "symlink escapes the guest root"):
            self.build()

    def test_allows_safe_relative_rootfs_symlink(self):
        safe = self.rootfs / "usr/lib/libc-alias.so"
        safe.symlink_to("../../etc/os-release")
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["pack_id"], "nex-test-runtime")

    def test_large_file_inventory_uses_compact_supported_manifest(self):
        inventory = self.rootfs / "usr/share/nex-inventory"
        inventory.mkdir(parents=True)
        for index in range(2500):
            (inventory / ("entry-%04d.dat" % index)).write_bytes(b"x")

        digest = self.build()
        with zipfile.ZipFile(self.package) as archive:
            manifest_payload = archive.read("manifest.json")
        self.assertGreater(len(manifest_payload), 256 * 1024)
        self.assertLess(len(manifest_payload), 8 * 1024 * 1024)
        result = verify_archive(self.package, digest)
        self.assertGreaterEqual(result["filesystem_objects"], 2500)

    def test_allows_debian_multiarch_colon_in_rootfs_filename(self):
        package_info = self.rootfs / "var/lib/dpkg/info/gcc-12-base:arm64.list"
        package_info.parent.mkdir(parents=True, exist_ok=True)
        package_info.write_text("package fixture\\n", encoding="utf-8")

        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["pack_id"], "nex-test-runtime")
        with zipfile.ZipFile(self.package) as archive:
            manifest = json.loads(archive.read("manifest.json"))
        paths = {
            item["path"]
            for component in manifest["components"]
            for item in component["files"]
        }
        self.assertIn(
            "rootfs/var/lib/dpkg/info/gcc-12-base:arm64.list",
            paths,
        )

    def test_rejects_colon_in_host_component_filename(self):
        host_file = self.root / "components/proot/bin/invalid:name"
        host_file.write_bytes(b"not a runtime object")
        with self.assertRaisesRegex(PackError, "non-canonical archive path"):
            self.build()

    def test_rejects_windows_drive_like_rootfs_segment(self):
        drive_path = self.rootfs / "C:/unsafe"
        drive_path.parent.mkdir(parents=True, exist_ok=True)
        drive_path.write_bytes(b"not allowed")
        with self.assertRaisesRegex(PackError, "non-canonical archive path"):
            self.build()

    def test_rejects_special_files(self):
        fifo = self.rootfs / "unsupported.pipe"
        os.mkfifo(fifo)
        with self.assertRaisesRegex(PackError, "unsupported special file"):
            self.build()


if __name__ == "__main__":
    unittest.main()
