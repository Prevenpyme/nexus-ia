"""Pruebas unitarias de seguridad, configuración fail-closed, redacción y solapamiento de rutas."""

from __future__ import annotations

import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from nexus_bridge.config import AuthorizedProject, BridgeConfig, load_config
from nexus_bridge.security import paths_overlap, redact_sensitive, redact_string, verify_token

VALID_TOKEN = "nexus_test_token_seguro_de_al_menos_32_caracteres_123456"


class TestSecurityAndConfig(unittest.TestCase):
    def test_token_fail_closed_when_missing_or_short(self) -> None:
        with self.assertRaises(ValueError):
            BridgeConfig(api_token="")
        with self.assertRaises(ValueError):
            BridgeConfig(api_token="demasiado_corto")

    def test_reject_wildcard_and_public_bind_hosts(self) -> None:
        with self.assertRaises(ValueError):
            BridgeConfig(api_token=VALID_TOKEN, host="0.0.0.0")
        with self.assertRaises(ValueError):
            BridgeConfig(api_token=VALID_TOKEN, host="::")
        with self.assertRaises(ValueError):
            BridgeConfig(api_token=VALID_TOKEN, host="100.64.0.10", allow_non_loopback=False)
        with self.assertRaises(ValueError):
            BridgeConfig(api_token=VALID_TOKEN, host="8.8.8.8", allow_non_loopback=True)

        # Loopback permitido por defecto; IP Tailscale CGNAT solo con opt-in explícito
        cfg_local = BridgeConfig(api_token=VALID_TOKEN, host="127.0.0.1")
        self.assertEqual(cfg_local.host, "127.0.0.1")
        cfg_ts = BridgeConfig(api_token=VALID_TOKEN, host="100.80.12.34", allow_non_loopback=True)
        self.assertEqual(cfg_ts.host, "100.80.12.34")

    def test_reject_unsafe_agent_modes(self) -> None:
        for unsafe_mode in ("auto", "always-proceed", "accept-edits", "dangerously-skip-permissions"):
            with self.assertRaises(ValueError):
                BridgeConfig(api_token=VALID_TOKEN, default_agent_mode=unsafe_mode)  # type: ignore[arg-type]

    def test_reject_token_stored_in_json_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg_path = Path(tmp) / "bad_config.json"
            cfg_path.write_text(json.dumps({"api_token": VALID_TOKEN}), encoding="utf-8")
            with mock.patch.dict(os.environ, {"NEXUS_IA_API_TOKEN": VALID_TOKEN}, clear=False):
                with self.assertRaises(ValueError):
                    load_config(cfg_path)

    def test_load_config_from_env_and_json_clean(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            proj_dir = Path(tmp) / "proj_a"
            proj_dir.mkdir()
            cfg_path = Path(tmp) / "config.json"
            cfg_path.write_text(
                json.dumps(
                    {
                        "host": "127.0.0.1",
                        "port": 8766,
                        "backend": "acp",
                        "allowed_projects": [{"id": "p1", "name": "Proyecto 1", "path": str(proj_dir)}],
                    }
                ),
                encoding="utf-8",
            )
            with mock.patch.dict(os.environ, {"NEXUS_IA_API_TOKEN": VALID_TOKEN}, clear=False):
                cfg = load_config(cfg_path)
            self.assertEqual(cfg.port, 8766)
            self.assertIn("p1", cfg.allowed_projects)
            self.assertEqual(cfg.allowed_projects["p1"].path, proj_dir.resolve())

    def test_redaction_strips_secrets_recursively(self) -> None:
        raw = {
            "authorization": "Bearer super_secret_token_999999",
            "nested": {
                "api_key": "AIzaSyDummyKey12345678901234567890",
                "note": "Header Bearer tok_abc12345 y password=miClaveSecreta",
            },
            "safe": "texto normal",
        }
        redacted = redact_sensitive(raw)
        self.assertEqual(redacted["authorization"], "[REDACTED]")
        self.assertEqual(redacted["nested"]["api_key"], "[REDACTED]")
        self.assertNotIn("tok_abc12345", redacted["nested"]["note"])
        self.assertNotIn("miClaveSecreta", redacted["nested"]["note"])
        self.assertEqual(redacted["safe"], "texto normal")
        self.assertNotIn("AIzaSyDummyKey12345678901234567890", redact_string("key AIzaSyDummyKey12345678901234567890"))

    def test_verify_token_constant_time(self) -> None:
        self.assertTrue(verify_token(VALID_TOKEN, VALID_TOKEN))
        self.assertFalse(verify_token(VALID_TOKEN + "x", VALID_TOKEN))
        self.assertFalse(verify_token(None, VALID_TOKEN))

    def test_workspace_path_overlap_detection(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            child = root / "subproyecto"
            sibling = root / "otro"
            child.mkdir()
            sibling.mkdir()

            self.assertTrue(paths_overlap(root, root))
            self.assertTrue(paths_overlap(root, child))
            self.assertTrue(paths_overlap(child, root))
            self.assertFalse(paths_overlap(child, sibling))


if __name__ == "__main__":
    unittest.main()
