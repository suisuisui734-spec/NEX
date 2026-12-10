import importlib.util
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location(
    "patch_box64_mobile_profile", ROOT / "patch_box64_mobile_profile.py"
)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


class MobileBox64ProfileTests(unittest.TestCase):
    def test_caps_only_wine_and_wine64(self):
        source = """# global defaults
[wine]
BOX64_MAXCPU=64
BOX64_DYNAREC_BIGBLOCK=0

[wine64]
BOX64_MAXCPU=64

[SomeGame.exe]
BOX64_MAXCPU=4
"""
        result = MODULE.patch_text(source, 8)
        self.assertIn("[wine]\nBOX64_MAXCPU=8 ; NEX ARM64 mobile profile", result)
        self.assertIn("[wine64]\nBOX64_MAXCPU=8 ; NEX ARM64 mobile profile", result)
        self.assertIn("[SomeGame.exe]\nBOX64_MAXCPU=4", result)
        self.assertEqual(result.count("BOX64_MAXCPU=8"), 2)

    def test_adds_missing_wine_cpu_setting(self):
        source = "[wine]\nBOX64_DYNAREC_BIGBLOCK=0\n\n[wine64]\n"
        result = MODULE.patch_text(source, 8)
        self.assertIn("[wine]\nBOX64_DYNAREC_BIGBLOCK=0\nBOX64_MAXCPU=8", result)
        self.assertIn("[wine64]\nBOX64_MAXCPU=8", result)

    def test_patch_is_idempotent(self):
        source = "[wine]\nBOX64_MAXCPU=64\n[wine64]\nBOX64_MAXCPU=64\n"
        once = MODULE.patch_text(source, 8)
        twice = MODULE.patch_text(once, 8)
        self.assertEqual(once, twice)

    def test_requires_both_wine_sections(self):
        with self.assertRaises(ValueError):
            MODULE.patch_text("[wine]\nBOX64_MAXCPU=64\n", 8)

    def test_rejects_duplicate_target_settings(self):
        source = "[wine]\nBOX64_MAXCPU=64\nBOX64_MAXCPU=32\n[wine64]\n"
        with self.assertRaises(ValueError):
            MODULE.patch_text(source, 8)


if __name__ == "__main__":
    unittest.main()
