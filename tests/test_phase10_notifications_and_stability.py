"""Pruebas automáticas de Fase 10 (Bridge): notificaciones Windows 11 seguras y eventos de contexto."""

from __future__ import annotations

import os
import unittest

from nexus_bridge import __version__
from nexus_bridge.windows_notifier import WindowsToastNotifier, build_safe_toast_payload


class TestPhase10WindowsNotifications(unittest.TestCase):
    def test_01_version_is_0_10_0(self) -> None:
        self.assertEqual(__version__, "1.4.3")

    def test_02_toast_payload_redacts_secrets_for_lockscreen_safety(self) -> None:
        title, body = build_safe_toast_payload(
            title="Trabajo completado",
            body="Se usó token Bearer abcdef1234567890abcdef1234567890 y clave sk-1234567890abcdefghijklmnop",
            project_name="CALCULADORA",
        )
        self.assertIn("CALCULADORA", title)
        self.assertNotIn("abcdef1234567890abcdef1234567890", body)
        self.assertNotIn("sk-1234567890abcdefghijklmnop", body)
        self.assertIn("[REDACTED", body)

    def test_03_notifier_respects_disable_env_flag(self) -> None:
        old = os.environ.get("NEXUS_IA_DISABLE_WINDOWS_TOASTS")
        try:
            os.environ["NEXUS_IA_DISABLE_WINDOWS_TOASTS"] = "1"
            notifier = WindowsToastNotifier(enabled=True)
            self.assertFalse(notifier.is_active())
        finally:
            if old is None:
                os.environ.pop("NEXUS_IA_DISABLE_WINDOWS_TOASTS", None)
            else:
                os.environ["NEXUS_IA_DISABLE_WINDOWS_TOASTS"] = old


if __name__ == "__main__":
    unittest.main()
