"""Pruebas unitarias de seguridad del adaptador alternativo HeadlessStreamBackend."""

from __future__ import annotations

import unittest

from nexus_bridge.backends.headless_backend import HeadlessStreamBackend


class TestHeadlessStreamBackend(unittest.TestCase):
    def test_capabilities_declare_no_interactive_approvals(self) -> None:
        backend = HeadlessStreamBackend()
        self.assertEqual(backend.backend_name, "headless")
        self.assertFalse(backend.capabilities.interactive_approvals)
        self.assertTrue(backend.capabilities.streaming)

    def test_command_never_weakens_permissions(self) -> None:
        backend = HeadlessStreamBackend(agy_executable="agy", use_sandbox=True)
        cmd = backend.build_command("Hola", real_conversation_id="conv-123", mode="plan", model="gemini-4-neon-high")
        self.assertNotIn("--dangerously-skip-permissions", cmd)
        self.assertIn("--output-format", cmd)
        self.assertIn("stream-json", cmd)
        self.assertIn("--conversation", cmd)
        self.assertIn("conv-123", cmd)
        self.assertIn("--mode", cmd)
        self.assertIn("plan", cmd)
        self.assertIn("--sandbox", cmd)

    def test_rejects_unsafe_modes(self) -> None:
        backend = HeadlessStreamBackend()
        for bad_mode in ("auto", "accept-edits", "always-proceed"):
            with self.assertRaises(ValueError):
                backend.build_command("Hola", mode=bad_mode)


if __name__ == "__main__":
    unittest.main()
