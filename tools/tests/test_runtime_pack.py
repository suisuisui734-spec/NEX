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
        (self.root / "components/box64/bin").mkdir(parents=True)
        (self.root / "components/wine/bin").mkdir(parents=True)
        (self.root / "components/box64/bin/box64").write_bytes(elf(183))
        (self.root / "components/wine/bin/wine64").write_bytes(elf(62))
        self.descriptor = {
            "pack_id": "nex-test-runtime",
            "version": "0.1.0",
            "target": {
                "os": "android",
                "abi": "arm64-v8a",
                "libc": "bionic",
                "min_api": 26
            },
            "components": [
                {
                    "id": "box64",
                    "kind": "box64",
                    "version": "test",
                    "required": True,
                    "execution": "host-native",
                    "host_abi": "arm64-v8a",
                    "libc": "bionic",
                    "entrypoint": "components/box64/bin/box64",
                    "files": [
                        {"path": "components/box64/bin/box64", "executable": True}
                    ]
                },
                {
                    "id": "wine",
                    "kind": "wine-wow64",
                    "version": "test",
                    "required": True,
                    "execution": "box64-guest",
                    "guest_abi": "x86_64-linux-gnu",
                    "entrypoint": "components/wine/bin/wine64",
                    "files": [
                        {"path": "components/wine/bin/wine64", "executable": True}
                    ]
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

    def test_build_and_verify_valid_arm64_bionic_pack(self):
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["pack_id"], "nex-test-runtime")
        self.assertEqual(result["files"], 2)

    def test_builds_component_directory_trees(self):
        for component in self.descriptor["components"]:
            component["root"] = component["entrypoint"].rsplit("/", 2)[0]
            component.pop("files")
        self.descriptor_path.write_text(json.dumps(self.descriptor), encoding="utf-8")
        digest = self.build()
        result = verify_archive(self.package, digest)
        self.assertEqual(result["files"], 2)

    def test_requires_out_of_band_archive_digest(self):
        self.build()
        with self.assertRaisesRegex(PackError, "trusted release digest"):
            verify_archive(self.package, "0" * 64)

    def test_rejects_path_traversal(self):
        self.descriptor["components"][0]["files"][0]["path"] = "../outside"
        self.descriptor_path.write_text(json.dumps(self.descriptor), encoding="utf-8")
        with self.assertRaisesRegex(PackError, "unsafe archive path"):
            self.build()

    def test_rejects_wrong_box64_host_architecture(self):
        (self.root / "components/box64/bin/box64").write_bytes(elf(62))
        with self.assertRaisesRegex(PackError, "AArch64 ELF"):
            self.build()

    def test_rejects_wrong_wine_guest_architecture(self):
        (self.root / "components/wine/bin/wine64").write_bytes(elf(183))
        with self.assertRaisesRegex(PackError, "x86_64 ELF"):
            self.build()

    def test_rejects_component_checksum_mismatch(self):
        digest = self.build()
        altered = self.root / "tampered.nexpak"
        with zipfile.ZipFile(self.package, "r") as source, zipfile.ZipFile(altered, "w") as target:
            for entry in source.infolist():
                payload = source.read(entry.filename)
                if entry.filename == "components/wine/bin/wine64":
                    payload = bytes([payload[0] ^ 0x01]) + payload[1:]
                target.writestr(entry.filename, payload)
        new_digest = hashlib.sha256(altered.read_bytes()).hexdigest()
        with self.assertRaisesRegex(PackError, "checksum mismatch"):
            verify_archive(altered, new_digest)

    def test_rejects_undeclared_files(self):
        digest = self.build()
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
