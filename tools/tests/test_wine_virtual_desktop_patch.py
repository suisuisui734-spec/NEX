import tempfile
import unittest
from pathlib import Path

from patch_wine_virtual_desktop import ANCHOR, NEW, OLD, patch


class WineVirtualDesktopPatchTests(unittest.TestCase):
    def _source(self, body: str) -> Path:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        target = root / "dlls" / "win32u" / "window.c"
        target.parent.mkdir(parents=True)
        target.write_text(body, encoding="utf-8")
        return root

    @staticmethod
    def _function(parent_lookup: str = ANCHOR, guard: str = OLD) -> str:
        return (
            "static BOOL fixup_swp_flags( WINDOWPOS *winpos )\n"
            "{\n"
            "    HWND parent;\n"
            f"    {parent_lookup}\n"
            f"    {guard}\n"
            "    return TRUE;\n"
            "}\n"
        )

    def test_applies_null_parent_guard(self):
        root = self._source("/* unrelated */\n" + self._function())
        self.assertTrue(patch(root))
        updated = (root / "dlls/win32u/window.c").read_text(encoding="utf-8")
        self.assertIn(NEW, updated)
        self.assertNotIn(OLD, updated)

    def test_ignores_duplicate_parent_lookup_outside_target_function(self):
        root = self._source(
            "parent = NtUserGetAncestor( other, GA_PARENT );\n"
            + self._function()
            + "parent = NtUserGetAncestor( another, GA_PARENT );\n"
        )
        self.assertTrue(patch(root))

    def test_is_idempotent(self):
        root = self._source(self._function(guard=NEW))
        self.assertFalse(patch(root))

    def test_rejects_ambiguous_guard(self):
        root = self._source(
            self._function(guard=OLD + "\n    " + OLD)
        )
        with self.assertRaises(RuntimeError):
            patch(root)

    def test_rejects_missing_parent_lookup_in_target_function(self):
        root = self._source(
            self._function(parent_lookup="/* no parent lookup */")
        )
        with self.assertRaises(RuntimeError):
            patch(root)

    def test_rejects_missing_or_unbalanced_function(self):
        root = self._source("/* no function */\n" + OLD + "\n")
        with self.assertRaises(RuntimeError):
            patch(root)


if __name__ == "__main__":
    unittest.main()
