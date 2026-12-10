import tempfile
import unittest
from pathlib import Path

from patch_wine_virtual_desktop import NEW, OLD, patch


class WineVirtualDesktopPatchTests(unittest.TestCase):
    def _source(self, body: str) -> Path:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        target = root / "dlls" / "win32u" / "window.c"
        target.parent.mkdir(parents=True)
        target.write_text(body, encoding="utf-8")
        return root

    def test_applies_null_parent_guard(self):
        root = self._source(
            "parent = NtUserGetAncestor( winpos->hwnd, GA_PARENT );\n" + OLD + "\n"
        )
        self.assertTrue(patch(root))
        updated = (root / "dlls/win32u/window.c").read_text(encoding="utf-8")
        self.assertIn(NEW, updated)
        self.assertNotIn(OLD, updated)

    def test_is_idempotent(self):
        root = self._source(
            "parent = NtUserGetAncestor( winpos->hwnd, GA_PARENT );\n" + NEW + "\n"
        )
        self.assertFalse(patch(root))

    def test_rejects_ambiguous_or_changed_source(self):
        root = self._source(
            "parent = NtUserGetAncestor( winpos->hwnd, GA_PARENT );\n"
            + OLD + "\n" + OLD + "\n"
        )
        with self.assertRaises(RuntimeError):
            patch(root)

    def test_rejects_missing_anchor(self):
        root = self._source("/* unrelated source */\n" + OLD + "\n")
        with self.assertRaises(RuntimeError):
            patch(root)


if __name__ == "__main__":
    unittest.main()
