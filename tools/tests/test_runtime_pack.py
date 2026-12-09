import hashlib
import json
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
        fixtures = {
            "components/proot/bin/proot": elf(183),
            "rootfs/lib/ld-linux-aarch64.so.1": elf(183),
            "rootfs/usr/local/bin/box64": elf(183),
            "rootfs/opt/wine/bin/wine64": elf(62),
        }
        for relative, payload in fixtures.items():
            destination = self.root / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(payload)
            if destination.name in {"proot", "box64", "wine64"}:
                destination.chmod(0o755)

        self.descriptor = {
            "pack_id": "nex-test-runtime",
            "version": "0.1.0",
            "target": {
                "os": "android",
                "abi": "arm64-v8a",
                "host_libc": "bionic",
                "runtime_libc": "glibc",
                "min_api": 26
            },
            "components": [
                {
                    "id": "proot",
                    "kind": "proot-android",
                    "version": "test",
                    "required": True,
                    "execution": "android-native",
                    "host_abi": "arm64-v8a",
                    "libc": "bionic",
                    "root": "components/proot",
                    "entrypoint": "components/proot/bin/proot"
                },
                {
                    "id": "rootfs",
                    "kind": "linux-glibc-rootfs",
                    "version": "test",
                    "required": True,
                    "execution": "rootfs-data",
                    "root": "rootfs"
                },
                {
                    "id": "box64",
                    "kind": "box64",
                    "version": "test",
                    "required": True,
                    "execution": "proot-host",
                    "host_abi": "aarch64-linux-gnu",
                    "libc": "glibc",
                    "entrypoint": "rootfs/usr/local/bin/box64",
                    "files": []
                },
                {
                    "id": "wine",
                    "kind": "wine-wow64",
                    "version": "test",
                    "required": True,
                    "execution": "box64-guest",
                    "guest_abi": "x86_64-linux-gnu",
                    "entrypoint": "rootfs/opt/wine/bin/wine64",
                    "files": []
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

    def test_build_and_verify_proot_glibc_pack(self):
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["pack_id"], "nex-test-runtime")
        self.assertEqual(result["files"], 4)

    def test_builds_full_rootfs_directory_tree(self):
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["files"], 4)

    def test_requires_out_of_band_archive_digest(self):
        self.build()
        with self.assertRaisesRegex(PackError, "trusted release digest"):
            verify_archive(self.package, "0" * 64)

    def test_rejects_path_traversal(self):
        self.descriptor["components"][0]["root"] = "../outside"
        self.descriptor_path.write_text(json.dumps(self.descriptor), encoding="utf-8")
        with self.assertRaisesRegex(PackError, "unsafe archive path"):
            self.build()

    def test_rejects_box64_guest_instead_of_aarch64_host(self):
        (self.root / "rootfs/usr/local/bin/box64").write_bytes(elf(62))
        with self.assertRaisesRegex(PackError, "AArch64 ELF"):
            self.build()

    def test_rejects_wrong_wine_guest_architecture(self):
        (self.root / "rootfs/opt/wine/bin/wine64").write_bytes(elf(183))
        with self.assertRaisesRegex(PackError, "x86_64 ELF"):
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
        with self.assertRaisesRegex(PackError, "checksum mismatch"):
            verify_archive(altered, new_digest)

    def test_rejects_undeclared_files(self):
        self.build()
        altered = self.root / "extra-file.nexpak"
        with zipfile.ZipFile(self.package, "r") as source, zipfile.ZipFile(altered, "w") as target:
            for entry in source.infolist():
                target.writestr(entry.filename, source.read(entry.filename))
            target.writestr("extra/payload.bin", b"unexpected")
        new_digest = hashlib.sha256(altered.read_bytes()).hexdigest()
        with self.assertRaisesRegex(PackError, "undeclared file"):
            verify_archive(altered, new_digest)


if __name__ == "__main__":
    unittest.main()
